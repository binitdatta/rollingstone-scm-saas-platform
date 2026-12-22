"""The approval inbox: requests from mcp-gateway's proposals, decisions by people, and execution as the approver.

Intake      ProposalCreated (scm.mcp-gateway.events.v1) becomes an approval_request under the tenant's matching policy.
            The action hash is computed again over exactly what the gateway hashed (command type, target service,
            tenant, payload); a proposal whose hash does not match, or whose intended call is not the one call its
            command type allows, becomes INVALID and can never be approved. ProposalWithdrawn cancels a PENDING request,
            ProposalExpired expires it.
Decisions   A person may decide the current stage only with one of its roles, at most once per request, and only on
            the action hash they were shown. One rejection ends the request. When a stage has its quorum of approvals
            the next stage opens; when the last one has it, the request is APPROVED and a single-use grant for that
            action hash is written.
Execution   Right after the approval that completes the request (and on retry after a failure), the inbox checks the
            hash once more, exchanges the approving person's token for one of the target service and makes the one
            call, with Idempotency-Key approval-<grant> (a retry after a lost answer does not create a second purchase
            order or adjustment). Success consumes the grant (EXECUTED); a refusal or an outage is recorded
            (EXECUTION_FAILED) and may be retried by anyone who may decide the last stage, until the grant expires.

Every change writes approval_history, business_audit and an outbox event (domain topic + audit envelope, category AI).
"""
from __future__ import annotations

import hashlib
import json
import logging
import uuid
from datetime import datetime, timedelta, timezone
from decimal import Decimal
from typing import Any

import httpx

from .config import Settings
from .db import Database
from .downstream import DomainClient, ExchangeError, TokenExchanger
from .outbox import add_event, canonical, iso, now_utc
from .policies import ACTIONS, edit as edit_policy_version, match, roles_of, stages_of
from .security import Actor

log = logging.getLogger(__name__)
CONSUMER = "approval-inbox-proposals"
SYSTEM = "approval-inbox"
OPEN_STATUSES = ("PENDING",)
RETRYABLE = ("APPROVED", "EXECUTION_FAILED")


class InboxError(Exception):
    def __init__(self, status: int, code: str, message: str, violations: list[dict] | None = None):
        super().__init__(message)
        self.status = status
        self.code = code
        self.violations = violations or []


def action_hash(command_type: str, target_service: str, tenant_id: str, payload: Any) -> bytes:
    """What mcp-gateway hashes when it records a proposal (gateway.py _record_proposal), byte for byte."""
    return hashlib.sha256(canonical({"commandType": command_type, "targetService": target_service, "tenantId": tenant_id,
                                     "payload": payload}).encode()).digest()


def _uuid(v: Any) -> uuid.UUID | None:
    try:
        return uuid.UUID(str(v))
    except (ValueError, TypeError):
        return None


def _u(b: Any) -> str | None:
    return str(uuid.UUID(bytes=bytes(b))) if b is not None else None


def _parse_ts(v: Any) -> datetime | None:
    if not v:
        return None
    try:
        return datetime.fromisoformat(str(v).replace("Z", "+00:00")).astimezone(timezone.utc).replace(tzinfo=None)
    except ValueError:
        return None


def _hour(dt: datetime) -> datetime:
    return dt.replace(minute=0, second=0, microsecond=0)


def _history(cur, tenant_id: str, request_id: int, status: str, actor: str, detail: str | None) -> None:
    cur.execute("INSERT INTO approval_history (tenant_id, request_id, status, occurred_at, actor, detail, created_by, updated_by) "
                "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (tenant_id, request_id, status, now_utc(), actor[:255], (detail or None) and detail[:500],
                                                     actor[:255], actor[:255]))


def _audit(cur, tenant_id: str, entity_id: int, operation: str, actor: str, correlation: str, changed: dict) -> None:
    cur.execute("INSERT INTO business_audit (tenant_id, entity_type, entity_id, operation, actor_subject, correlation_id, changed_fields) "
                "VALUES (%s,'ApprovalRequest',%s,%s,%s,%s,%s)", (tenant_id, entity_id, operation, actor[:255], correlation[:64],
                                                                 json.dumps(changed, default=str)))


def _metric(cur, tenant_id: str, policy_id: int, requested_at: datetime, column: str) -> None:
    """Counts per policy and hour of the request (so approved + rejected never exceed requests of that hour). Intake
    creates the hour's row; later outcomes update it. (An INSERT ... ON DUPLICATE KEY UPDATE would not do: MySQL checks
    the CHECK constraint on the row it tries to insert, before it finds the duplicate.)"""
    columns = ("request_count", "approved_count", "rejected_count", "executed_count", "failed_count")
    assert column in columns
    bucket = _hour(requested_at)
    if column != "request_count":
        cur.execute(f"UPDATE approval_metric SET {column} = {column} + 1, updated_by = %s WHERE tenant_id = %s AND policy_id = %s "
                    f"AND bucket_start = %s", (SYSTEM, tenant_id, policy_id, bucket))
        if cur.rowcount:
            return
    first = [1 if c in (column, "request_count") else 0 for c in columns]
    cur.execute(f"INSERT INTO approval_metric (tenant_id, policy_id, bucket_start, {', '.join(columns)}, created_by, updated_by) "
                f"VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s) ON DUPLICATE KEY UPDATE request_count = request_count + 1",
                (tenant_id, policy_id, bucket, *first, SYSTEM, SYSTEM))


def _bump(cur, r: dict) -> int:
    cur.execute("UPDATE approval_request SET row_version = row_version + 1 WHERE tenant_id = %s AND id = %s", (r["tenant_id"], r["id"]))
    r["row_version"] += 1
    return r["row_version"]


def _ai(r: dict, status: str | None) -> dict:
    ai = {"agentId": str(r["agent_client_id"])[:128], "executionId": _u(r["agent_run_uuid"]), "approvalRequired": True,
          "approvalId": _u(r["request_uuid"]), "toolName": r["command_type"]}
    if status:
        ai["approvalStatus"] = status
    return ai


def _event(cur, r: dict, event_type: str, actor: dict, correlation: str, payload: dict, outcome: str = "SUCCESS",
           approval_status: str | None = None, severity: str = "INFO", reason: str | None = None) -> None:
    version = _bump(cur, r)
    body = {"action": "approval." + event_type.removeprefix("Approval"), "key": _u(r["request_uuid"]), "approvalId": _u(r["request_uuid"]),
            "proposalId": _u(r["proposal_uuid"]), "commandType": r["command_type"], "targetService": r["target_service"],
            "agentClientId": r["agent_client_id"], "status": r["status"]}
    body.update(payload)
    event_id = add_event(cur, tenant_id=r["tenant_id"], aggregate_type="ApprovalRequest", aggregate_id=r["id"], aggregate_version=version,
                         event_type=event_type, actor=actor, correlation_id=correlation, payload=body,
                         audit={"category": "AI", "action": body["action"], "resourceType": "ApprovalRequest", "outcome": outcome,
                                "severity": severity, "reasonCode": reason,
                                "metadata": {"commandType": r["command_type"], "targetService": r["target_service"],
                                             "summary": str(r["summary"])[:300], "proposalId": body["proposalId"]},
                                "ai": _ai(r, approval_status)})
    if event_type in ("ApprovalRequestApproved", "ApprovalRequestRejected", "ApprovalActionExecuted", "ApprovalActionFailed"):
        cur.execute("INSERT INTO approval_callback (tenant_id, request_id, event_uuid, delivery_status, created_by, updated_by) "
                    "VALUES (%s,%s,%s,'QUEUED',%s,%s)", (r["tenant_id"], r["id"], uuid.UUID(event_id).bytes, SYSTEM, SYSTEM))


# ---------------------------------------------------------------------------------------------------------- intake

def apply_gateway_event(db: Database, settings: Settings, raw: bytes | str) -> str:
    """One message of scm.mcp-gateway.events.v1. Returns what happened (for logs and tests)."""
    try:
        e = json.loads(raw)
    except (ValueError, TypeError):
        return "ignored: not JSON"
    etype = e.get("eventType")
    if etype not in ("ProposalCreated", "ProposalWithdrawn", "ProposalExpired"):
        return "ignored: " + str(etype)
    event_id = _uuid(e.get("eventId"))
    p = e.get("payload") or {}
    proposal = _uuid(p.get("key"))
    tenant_id = e.get("tenantId")
    if event_id is None or proposal is None:
        return "ignored: no event or proposal id"
    with db.tx() as cur:
        cur.execute("SELECT status FROM tenant_registry WHERE tenant_id = %s", (tenant_id,))
        if cur.fetchone() is None:
            log.warning("Proposal %s of unknown tenant %s ignored", proposal, tenant_id)
            return "ignored: unknown tenant"
        cur.execute("SELECT 1 FROM inbox_event WHERE tenant_id = %s AND consumer_name = %s AND event_id = %s",
                    (tenant_id, CONSUMER, event_id.bytes))
        if cur.fetchone():
            return "duplicate"
        cur.execute("INSERT INTO inbox_event (tenant_id, consumer_name, event_id) VALUES (%s,%s,%s)", (tenant_id, CONSUMER, event_id.bytes))
        meta = e.get("metadata") or {}
        actor = {"type": meta.get("actorType") or "SYSTEM", "subject": meta.get("actorSubject"), "clientId": meta.get("actorClientId"),
                 "issuer": meta.get("actorIssuer")}
        corr = str(meta.get("correlationId") or proposal)
        if etype == "ProposalCreated":
            return _intake(cur, tenant_id, proposal, p, e, actor, corr)
        return _close_from_gateway(cur, tenant_id, proposal, "CANCELLED" if etype == "ProposalWithdrawn" else "EXPIRED", p, actor, corr)


def _intake(cur, tenant_id: str, proposal: uuid.UUID, p: dict, e: dict, actor: dict, corr: str) -> str:
    cur.execute("SELECT id FROM approval_request WHERE tenant_id = %s AND proposal_uuid = %s", (tenant_id, proposal.bytes))
    if cur.fetchone():
        return f"{proposal}: already in the inbox"
    command = str(p.get("commandType") or "")
    action = ACTIONS.get(command)
    if action is None:
        log.warning("Proposal %s has command type %s, which the inbox cannot carry out; ignored", proposal, command)
        return "ignored: unsupported command type " + command
    approval, run = _uuid(p.get("approvalId")), _uuid(p.get("agentRunId"))
    payload = p.get("payload") if isinstance(p.get("payload"), dict) else {}
    try:
        given = bytes.fromhex(str(p.get("actionHash") or ""))
    except ValueError:
        given = b""
    problems = []
    if approval is None or run is None:
        problems.append(("INCOMPLETE_PROPOSAL", "The proposal has no approval id or agent run id"))
        approval = approval or uuid.uuid4()
        run = run or uuid.UUID(int=0)
    if len(given) != 32 or given != action_hash(command, str(p.get("targetService")), tenant_id, payload):
        problems.append(("ACTION_HASH_MISMATCH", "The action hash does not match the proposal's content"))
    call = payload.get("intendedCall") or {}
    if p.get("targetService") != action.target_service or call.get("method") != action.method or not action.path.match(str(call.get("path") or "")) \
            or not isinstance(call.get("body"), dict):
        problems.append(("UNSUPPORTED_ACTION", f"A {command} proposal may only ask for {action.method} {action.path.pattern} "
                                               f"on {action.target_service}, with a request body"))
    magnitude = action.magnitude(payload)
    policy = match(cur, tenant_id, command, magnitude)
    if policy is None:
        log.warning("No ACTIVE approval policy for %s in tenant %s; proposal %s ignored", command, tenant_id, proposal)
        return f"ignored: no policy for {command}"
    now = now_utc()
    requested = min(_parse_ts(e.get("occurredAt")) or now, now)
    expires = min(_parse_ts(p.get("expiresAt")) or (requested + timedelta(seconds=policy["timeout_seconds"])),
                  requested + timedelta(seconds=policy["timeout_seconds"]))
    if expires <= requested:
        expires = requested + timedelta(seconds=1)
    status = "INVALID" if problems else ("EXPIRED" if expires <= now else "PENDING")
    stages = stages_of(cur, tenant_id, policy["id"])
    cur.execute("INSERT INTO approval_request (tenant_id, request_uuid, agent_run_uuid, policy_id, initiator_subject, action_hash, action_ref, "
                "proposal_uuid, command_type, target_service, agent_client_id, invocation_uuid, summary, rationale, payload, magnitude, "
                "current_stage, status, requested_at, expires_at, created_by, updated_by) "
                "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                (tenant_id, approval.bytes, run.bytes, policy["id"], str(p.get("agentClientId") or actor.get("clientId") or "agent")[:255],
                 given if len(given) == 32 else b"\0" * 32, f"mcp-gateway:proposal:{proposal}", proposal.bytes, command,
                 action.target_service, str(p.get("agentClientId") or "agent")[:255],
                 _uuid(p.get("invocationId")).bytes if _uuid(p.get("invocationId")) else None, str(p.get("summary") or command)[:500],
                 (p.get("rationale") or None) and str(p["rationale"])[:2000], json.dumps(payload, default=str), magnitude,
                 1 if status == "PENDING" else None, status, requested, expires, SYSTEM, SYSTEM))
    rid = cur.lastrowid
    for t, ref in dict.fromkeys(action.scopes(payload)):
        cur.execute("INSERT INTO request_scope (tenant_id, request_id, scope_type, scope_ref, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                    (tenant_id, rid, t, ref[:100], SYSTEM, SYSTEM))
    etype, eref, icode, amount = action.impact(payload)
    cur.execute("INSERT INTO approval_impact (tenant_id, request_id, entity_type, entity_ref, impact_code, estimated_amount, currency_code, "
                "created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,NULL,%s,%s)", (tenant_id, rid, etype, eref, icode, amount, SYSTEM, SYSTEM))
    cur.execute("INSERT INTO approval_evidence (tenant_id, request_id, evidence_ref, evidence_hash, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                (tenant_id, rid, f"mcp-gateway:tool-call:{p.get('invocationId')}", hashlib.sha256(canonical(payload).encode()).digest(),
                 SYSTEM, SYSTEM))
    if status == "PENDING" and stages:
        cur.execute("INSERT INTO stage_instance (tenant_id, request_id, stage_id, status, created_by, updated_by) VALUES (%s,%s,%s,'OPEN',%s,%s)",
                    (tenant_id, rid, stages[0]["id"], SYSTEM, SYSTEM))
    for code, detail in problems:
        cur.execute("INSERT INTO approval_exception (tenant_id, request_id, reason, status, http_status, detail, occurred_at, created_by, updated_by) "
                    "VALUES (%s,%s,%s,'CLOSED',NULL,%s,%s,%s,%s)", (tenant_id, rid, code, detail[:1000], now, SYSTEM, SYSTEM))
    if status == "EXPIRED":
        cur.execute("INSERT INTO approval_expiration (tenant_id, request_id, expired_at, created_by, updated_by) VALUES (%s,%s,%s,%s,%s)",
                    (tenant_id, rid, now, SYSTEM, SYSTEM))
    by = str(p.get("agentClientId") or "agent")
    _history(cur, tenant_id, rid, status, by, f"policy {policy['policy_code']} v{policy['version']}"
             + (": " + "; ".join(c for c, _ in problems) if problems else ""))
    _metric(cur, tenant_id, policy["id"], requested, "request_count")
    cur.execute("SELECT * FROM approval_request WHERE tenant_id = %s AND id = %s", (tenant_id, rid))
    r = cur.fetchone()
    _event(cur, r, "ApprovalRequestCreated", actor, corr,
           {"policy": policy["policy_code"], "policyVersion": policy["version"], "stages": len(stages), "expiresAt": iso(expires),
            "magnitude": str(magnitude), "problems": [c for c, _ in problems] or None},
           outcome="PENDING" if status == "PENDING" else "FAILURE", approval_status="PENDING" if status == "PENDING" else None,
           severity="INFO" if status == "PENDING" else "WARNING", reason=problems[0][0] if problems else None)
    return f"{proposal}: {status} under {policy['policy_code']} v{policy['version']}"


def _close_from_gateway(cur, tenant_id: str, proposal: uuid.UUID, status: str, p: dict, actor: dict, corr: str) -> str:
    cur.execute("SELECT * FROM approval_request WHERE tenant_id = %s AND proposal_uuid = %s FOR UPDATE", (tenant_id, proposal.bytes))
    r = cur.fetchone()
    if r is None:
        return f"ignored: {proposal} is not in the inbox"
    if r["status"] != "PENDING":
        log.info("Proposal %s %s at the gateway, but the request is already %s", proposal, status, r["status"])
        return f"{proposal}: {status} ignored, request is {r['status']}"
    now = now_utc()
    note = str(p.get("note") or ("withdrawn at the MCP gateway" if status == "CANCELLED" else "expired at the MCP gateway"))
    by = str(actor.get("clientId") or actor.get("subject") or "mcp-gateway")
    if status == "CANCELLED":
        cur.execute("INSERT INTO approval_cancellation (tenant_id, request_id, request_uuid, actor, reason, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, r["id"], bytes(r["request_uuid"]), by[:255], note[:1000], SYSTEM, SYSTEM))
    else:
        cur.execute("INSERT INTO approval_expiration (tenant_id, request_id, expired_at, created_by, updated_by) VALUES (%s,%s,%s,%s,%s)",
                    (tenant_id, r["id"], now, SYSTEM, SYSTEM))
    cur.execute("UPDATE stage_instance SET status = %s, completed_at = %s, updated_by = %s WHERE tenant_id = %s AND request_id = %s AND status = 'OPEN'",
                (status, now, SYSTEM, tenant_id, r["id"]))
    cur.execute("UPDATE approval_request SET status = %s, current_stage = NULL, decided_at = %s, updated_by = %s WHERE tenant_id = %s AND id = %s",
                (status, now, by[:255], tenant_id, r["id"]))
    r["status"] = status
    _history(cur, tenant_id, r["id"], status, by, note)
    _audit(cur, tenant_id, r["id"], "UPDATE", by, corr, {"status": ["PENDING", status], "note": note})
    _event(cur, r, "ApprovalRequestCancelled" if status == "CANCELLED" else "ApprovalRequestExpired", actor, corr, {"note": note})
    return f"{proposal}: PENDING -> {status}"


def expire_requests(db: Database) -> int:
    """PENDING requests past expires_at become EXPIRED (the gateway expires the proposal at the same moment)."""
    n = 0
    with db.tx() as cur:
        cur.execute("SELECT * FROM approval_request WHERE status = 'PENDING' AND expires_at <= UTC_TIMESTAMP(6) ORDER BY expires_at LIMIT 200 "
                    "FOR UPDATE SKIP LOCKED")
        for r in list(cur.fetchall()):
            now = now_utc()
            cur.execute("INSERT INTO approval_expiration (tenant_id, request_id, expired_at, created_by, updated_by) VALUES (%s,%s,%s,%s,%s)",
                        (r["tenant_id"], r["id"], now, SYSTEM, SYSTEM))
            cur.execute("UPDATE stage_instance SET status = 'EXPIRED', completed_at = %s, updated_by = %s WHERE tenant_id = %s AND request_id = %s "
                        "AND status = 'OPEN'", (now, SYSTEM, r["tenant_id"], r["id"]))
            cur.execute("UPDATE approval_request SET status = 'EXPIRED', current_stage = NULL, decided_at = %s, updated_by = %s "
                        "WHERE tenant_id = %s AND id = %s", (now, SYSTEM, r["tenant_id"], r["id"]))
            r["status"] = "EXPIRED"
            _history(cur, r["tenant_id"], r["id"], "EXPIRED", SYSTEM, "nobody decided in time")
            _event(cur, r, "ApprovalRequestExpired", {"type": "SYSTEM", "subject": SYSTEM}, _u(r["request_uuid"]), {"note": "nobody decided in time"})
            n += 1
    return n


# ---------------------------------------------------------------------------------------------------------- decisions

class Inbox:
    def __init__(self, settings: Settings, db: Database, exchanger: TokenExchanger, domain: DomainClient):
        self.s = settings
        self.db = db
        self.exchanger = exchanger
        self.domain = domain

    def _lock(self, cur, tenant_id: str, request_id: str) -> dict:
        rid = _uuid(request_id)
        if rid is None:
            raise InboxError(404, "REQUEST_NOT_FOUND", "No such approval request")
        cur.execute("SELECT * FROM approval_request WHERE tenant_id = %s AND request_uuid = %s FOR UPDATE", (tenant_id, rid.bytes))
        r = cur.fetchone()
        if r is None:
            raise InboxError(404, "REQUEST_NOT_FOUND", "No such approval request")
        return r

    def decide(self, tenant_id: str, request_id: str, actor: Actor, access_token: str | None, decision: str, justification: str | None,
               shown_hash: str | None, correlation: str) -> dict:
        """APPROVE or REJECT the current stage. Returns the request's outcome (and the execution's, when this completed it)."""
        decision = decision.upper()
        justification = (justification or "").strip()
        if decision not in ("APPROVE", "REJECT"):
            raise InboxError(400, "VALIDATION_FAILED", "decision must be APPROVE or REJECT")
        if decision == "REJECT" and not 10 <= len(justification) <= 1000:
            raise InboxError(400, "VALIDATION_FAILED", "A rejection needs a justification of 10-1000 characters",
                             [{"field": "justification", "message": "10-1000 characters"}])
        if len(justification) > 1000:
            raise InboxError(400, "VALIDATION_FAILED", "justification: at most 1000 characters")
        expired = False
        execute = False
        with self.db.tx() as cur:
            r = self._lock(cur, tenant_id, request_id)
            if r["status"] == "PENDING" and r["expires_at"] <= now_utc():
                expired = True
            elif r["status"] != "PENDING":
                raise InboxError(409, "REQUEST_NOT_PENDING", f"The request is {r['status']}; only PENDING requests are decided")
            else:
                if not shown_hash or shown_hash.lower() != bytes(r["action_hash"]).hex():
                    raise InboxError(409, "ACTION_CHANGED", "The action hash you decided on is not this request's: reload the request and "
                                                            "check what would be done")
                stages = stages_of(cur, tenant_id, r["policy_id"])
                stage = next(s for s in stages if s["sequence_no"] == r["current_stage"])
                roles = roles_of(stage)
                if not actor.has_any(roles):
                    raise InboxError(403, "NOT_AN_APPROVER", f"Stage {stage['sequence_no']} ({stage['name']}) is decided by: "
                                                             + ", ".join(sorted(roles)))
                cur.execute("SELECT si.id AS stage_instance_id, s.sequence_no FROM approval_decision d "
                            "JOIN approval_candidate c ON c.tenant_id = d.tenant_id AND c.id = d.candidate_id "
                            "JOIN stage_instance si ON si.tenant_id = d.tenant_id AND si.id = d.stage_instance_id "
                            "JOIN approval_stage s ON s.tenant_id = si.tenant_id AND s.id = si.stage_id "
                            "WHERE si.tenant_id = %s AND si.request_id = %s AND c.approver_subject = %s", (tenant_id, r["id"], actor.subject))
                prior = cur.fetchone()
                if prior:
                    raise InboxError(409, "ALREADY_DECIDED", f"You already decided stage {prior['sequence_no']} of this request; "
                                                             "another person must decide")
                cur.execute("SELECT id FROM stage_instance WHERE tenant_id = %s AND request_id = %s AND stage_id = %s FOR UPDATE",
                            (tenant_id, r["id"], stage["id"]))
                si = cur.fetchone()["id"]
                now = now_utc()
                cur.execute("INSERT INTO approval_candidate (tenant_id, stage_instance_id, approver_subject, approver_name, roles_held, "
                            "entitlement_ref, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,NULL,%s,%s)",
                            (tenant_id, si, actor.subject, actor.display[:255], " ".join(sorted(actor.roles))[:500], actor.display[:255],
                             actor.display[:255]))
                cand = cur.lastrowid
                cur.execute("INSERT INTO approval_decision (tenant_id, stage_instance_id, candidate_id, decision, justification, decided_at, "
                            "action_hash, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                            (tenant_id, si, cand, decision, justification or "Approved", now, bytes(r["action_hash"]), actor.display[:255],
                             actor.display[:255]))
                info = actor.info()
                if decision == "REJECT":
                    self._finish_stage(cur, tenant_id, si, "REJECTED", now)
                    cur.execute("UPDATE approval_request SET status = 'REJECTED', current_stage = NULL, decided_at = %s, updated_by = %s "
                                "WHERE tenant_id = %s AND id = %s", (now, actor.display[:255], tenant_id, r["id"]))
                    r["status"] = "REJECTED"
                    _history(cur, tenant_id, r["id"], "REJECTED", actor.display, f"stage {stage['sequence_no']} ({stage['name']}): {justification}")
                    _audit(cur, tenant_id, r["id"], "REJECT", actor.display, correlation, {"status": ["PENDING", "REJECTED"], "note": justification})
                    _metric(cur, tenant_id, r["policy_id"], r["requested_at"], "rejected_count")
                    _event(cur, r, "ApprovalRequestRejected", info, correlation,
                           {"decidedBy": actor.display, "note": justification, "stage": stage["sequence_no"]},
                           outcome="SUCCESS", approval_status="REJECTED")
                else:
                    cur.execute("SELECT COUNT(*) AS n FROM approval_decision WHERE tenant_id = %s AND stage_instance_id = %s AND decision = 'APPROVE'",
                                (tenant_id, si))
                    approvals = cur.fetchone()["n"]
                    detail = f"stage {stage['sequence_no']} ({stage['name']}): approval {approvals} of {stage['quorum']}"
                    if approvals < stage["quorum"]:
                        _history(cur, tenant_id, r["id"], "PENDING", actor.display, detail)
                        _audit(cur, tenant_id, r["id"], "APPROVE", actor.display, correlation, {"stage": stage["sequence_no"], "approvals": approvals})
                        _event(cur, r, "ApprovalDecisionRecorded", info, correlation,
                               {"decidedBy": actor.display, "stage": stage["sequence_no"], "approvals": approvals, "quorum": stage["quorum"]},
                               outcome="PENDING", approval_status="PENDING")
                    else:
                        self._finish_stage(cur, tenant_id, si, "APPROVED", now)
                        nxt = next((s for s in stages if s["sequence_no"] > stage["sequence_no"]), None)
                        if nxt is not None:
                            cur.execute("INSERT INTO stage_instance (tenant_id, request_id, stage_id, status, created_by, updated_by) "
                                        "VALUES (%s,%s,%s,'OPEN',%s,%s)", (tenant_id, r["id"], nxt["id"], SYSTEM, SYSTEM))
                            cur.execute("UPDATE approval_request SET current_stage = %s, updated_by = %s WHERE tenant_id = %s AND id = %s",
                                        (nxt["sequence_no"], actor.display[:255], tenant_id, r["id"]))
                            _history(cur, tenant_id, r["id"], "PENDING", actor.display, detail + f"; stage {nxt['sequence_no']} ({nxt['name']}) opens")
                            _audit(cur, tenant_id, r["id"], "APPROVE", actor.display, correlation,
                                   {"stage": [stage["sequence_no"], nxt["sequence_no"]]})
                            _event(cur, r, "ApprovalStageCompleted", info, correlation,
                                   {"decidedBy": actor.display, "stage": stage["sequence_no"], "nextStage": nxt["sequence_no"]},
                                   outcome="PENDING", approval_status="PENDING")
                        else:
                            cur.execute("UPDATE approval_request SET status = 'APPROVED', current_stage = NULL, decided_at = %s, updated_by = %s "
                                        "WHERE tenant_id = %s AND id = %s", (now, actor.display[:255], tenant_id, r["id"]))
                            r["status"] = "APPROVED"
                            cur.execute("INSERT INTO approval_grant (tenant_id, request_id, grant_uuid, action_hash, expires_at, created_by, updated_by) "
                                        "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant_id, r["id"], uuid.uuid4().bytes, bytes(r["action_hash"]),
                                                                       max(r["expires_at"], now + timedelta(hours=1)), actor.display[:255],
                                                                       actor.display[:255]))
                            _history(cur, tenant_id, r["id"], "APPROVED", actor.display, detail)
                            _audit(cur, tenant_id, r["id"], "APPROVE", actor.display, correlation, {"status": ["PENDING", "APPROVED"]})
                            _metric(cur, tenant_id, r["policy_id"], r["requested_at"], "approved_count")
                            _event(cur, r, "ApprovalRequestApproved", info, correlation,
                                   {"decidedBy": actor.display, "note": justification or None, "stage": stage["sequence_no"]},
                                   approval_status="APPROVED")
                            execute = True
        if expired:
            expire_requests(self.db)
            raise InboxError(409, "REQUEST_EXPIRED", "The request expired before your decision")
        if execute:
            return self._execute(tenant_id, request_id, actor, access_token, correlation)
        return {"approvalId": request_id, "status": r["status"]}

    @staticmethod
    def _finish_stage(cur, tenant_id: str, si: int, status: str, now: datetime) -> None:
        cur.execute("UPDATE stage_instance SET status = %s, completed_at = %s, updated_by = %s WHERE tenant_id = %s AND id = %s",
                    (status, now, SYSTEM, tenant_id, si))

    def retry(self, tenant_id: str, request_id: str, actor: Actor, access_token: str | None, correlation: str) -> dict:
        with self.db.tx() as cur:
            r = self._lock(cur, tenant_id, request_id)
            if r["status"] not in RETRYABLE:
                raise InboxError(409, "NOT_RETRYABLE", f"The request is {r['status']}; only an approved request whose execution failed is retried")
            last = stages_of(cur, tenant_id, r["policy_id"])[-1]
            if not actor.has_any(roles_of(last)):
                raise InboxError(403, "NOT_AN_APPROVER", f"Retrying needs a role of the last stage ({last['name']}): "
                                                         + ", ".join(sorted(roles_of(last))))
        return self._execute(tenant_id, request_id, actor, access_token, correlation)

    def comment(self, tenant_id: str, request_id: str, actor: Actor, text: str, correlation: str) -> dict:
        text = (text or "").strip()
        if not 2 <= len(text) <= 1000:
            raise InboxError(400, "VALIDATION_FAILED", "A comment has 2-1000 characters", [{"field": "comment", "message": "2-1000 characters"}])
        with self.db.tx() as cur:
            r = self._lock(cur, tenant_id, request_id)
            cur.execute("INSERT INTO approval_comment (tenant_id, request_id, author_subject, comment, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s)",
                        (tenant_id, r["id"], actor.display[:255], text, actor.display[:255], actor.display[:255]))
            cid = cur.lastrowid
            _audit(cur, tenant_id, r["id"], "UPDATE", actor.display, correlation, {"comment": cid})
        return {"id": cid, "author": actor.display, "comment": text}

    def edit_policy(self, tenant_id: str, code: str, body: dict, actor: Actor, correlation: str) -> int:
        """A new version of an approval policy (policies.edit); requests already open keep the version they started with."""
        with self.db.tx() as cur:
            before, after, pid = edit_policy_version(cur, tenant_id, code, body, actor.display)
            cur.execute("INSERT INTO business_audit (tenant_id, entity_type, entity_id, operation, actor_subject, correlation_id, changed_fields) "
                        "VALUES (%s,'ApprovalPolicy',%s,'UPDATE',%s,%s,%s)",
                        (tenant_id, pid, actor.display[:255], correlation[:64], json.dumps({"before": before, "after": after}, default=str)))
            add_event(cur, tenant_id=tenant_id, aggregate_type="ApprovalPolicy", aggregate_id=pid, aggregate_version=0,
                      event_type="ApprovalPolicyChanged", actor=actor.info(), correlation_id=correlation,
                      payload={"action": "approval-policy.change", "key": code, "before": before, "after": after},
                      audit={"category": "CONFIGURATION", "action": "approval-policy.change", "resourceType": "ApprovalPolicy",
                             "outcome": "SUCCESS", "severity": "INFO",
                             "metadata": {"policy": code, "version": after["version"], "stages": len(after["stages"])}})
        return after["version"]

    # ------------------------------------------------------------------------------------------------- execution

    def _execute(self, tenant_id: str, request_id: str, actor: Actor, access_token: str | None, correlation: str) -> dict:
        """Carry out an APPROVED (or failed) request once, as `actor`. The request row stays locked during the call, so
        two people cannot run it at the same time."""
        with self.db.tx() as cur:
            r = self._lock(cur, tenant_id, request_id)
            if r["status"] not in RETRYABLE:
                raise InboxError(409, "NOT_RETRYABLE", f"The request is {r['status']}")
            cur.execute("SELECT * FROM approval_grant WHERE tenant_id = %s AND request_id = %s", (tenant_id, r["id"]))
            grant = cur.fetchone()
            payload = json.loads(r["payload"]) if isinstance(r["payload"], (str, bytes)) else r["payload"]
            action = ACTIONS.get(r["command_type"])
            call = (payload or {}).get("intendedCall") or {}
            failure: tuple[str, int | None, str] | None = None
            response = None
            if grant is None:
                failure = ("NO_GRANT", None, "No approval grant exists for this request")
            else:
                cur.execute("SELECT 1 FROM grant_consumption WHERE tenant_id = %s AND grant_id = %s", (tenant_id, grant["id"]))
                if cur.fetchone():
                    raise InboxError(409, "ALREADY_EXECUTED", "This approval was already used")
                computed = action_hash(r["command_type"], r["target_service"], tenant_id, payload)
                if computed != bytes(r["action_hash"]) or bytes(grant["action_hash"]) != bytes(r["action_hash"]):
                    failure = ("ACTION_HASH_MISMATCH", None, "The stored action no longer matches the approved hash; nothing was called")
                elif action is None or call.get("method") != action.method or not action.path.match(str(call.get("path") or "")):
                    failure = ("UNSUPPORTED_ACTION", None, "The intended call is not the one this action type allows; nothing was called")
                elif grant["expires_at"] <= now_utc():
                    failure = ("GRANT_EXPIRED", None, "The approval grant expired; nothing was called")
                elif not access_token:
                    failure = ("NO_APPROVER_TOKEN", None, "The approver's token is not available; sign in again and retry")
            if failure is None:
                target = self.s.targets[action.target_service]
                try:
                    token = self.exchanger.exchange(access_token, target.audience)
                    response = self.domain.call(target, call["method"], call["path"], call.get("body"), token,
                                                "approval-" + _u(grant["grant_uuid"]), correlation)
                    if not response.ok:
                        failure = ("DOMAIN_REFUSED" if 400 <= response.status < 500 else "DOMAIN_ERROR", response.status, response.problem())
                except ExchangeError as e:
                    failure = ("TOKEN_EXCHANGE_FAILED", e.status, f"Keycloak refused the token exchange: {e.error}: {e.description}")
                except httpx.HTTPError as e:
                    failure = ("DOMAIN_UNAVAILABLE", None, f"{action.target_service} did not answer: {type(e).__name__}")
            now = now_utc()
            info = actor.info()
            before = r["status"]
            if failure is None:
                ref, ui_path = action.result(payload, response.body)
                result = {"httpStatus": response.status, "uiPath": ui_path}
                if isinstance(response.body, dict):
                    result.update({k: response.body.get(k) for k in ("poNumber", "adjustmentNumber", "orderNumber", "status", "version", "revision")
                                   if response.body.get(k) is not None})
                cur.execute("INSERT INTO grant_consumption (tenant_id, grant_id, invocation_uuid, consumed_at, created_by, updated_by) "
                            "VALUES (%s,%s,%s,%s,%s,%s)", (tenant_id, grant["id"], uuid.uuid4().bytes, now, actor.display[:255], actor.display[:255]))
                cur.execute("UPDATE approval_request SET status = 'EXECUTED', executed_at = %s, executed_by = %s, result_ref = %s, result = %s, "
                            "updated_by = %s WHERE tenant_id = %s AND id = %s",
                            (now, actor.display[:255], ref[:255], json.dumps(result, default=str), actor.display[:255], tenant_id, r["id"]))
                cur.execute("UPDATE approval_exception SET status = 'RESOLVED', updated_by = %s WHERE tenant_id = %s AND request_id = %s AND status = 'OPEN'",
                            (actor.display[:255], tenant_id, r["id"]))
                r["status"] = "EXECUTED"
                _history(cur, tenant_id, r["id"], "EXECUTED", actor.display, ref)
                _audit(cur, tenant_id, r["id"], "UPDATE", actor.display, correlation, {"status": [before, "EXECUTED"], "result": ref})
                _metric(cur, tenant_id, r["policy_id"], r["requested_at"], "executed_count")
                _event(cur, r, "ApprovalActionExecuted", info, correlation, {"executedBy": actor.display, "resultRef": ref,
                                                                             "httpStatus": response.status}, approval_status="APPROVED")
                return {"approvalId": request_id, "status": "EXECUTED", "resultRef": ref, "resultUrl": self.s.ui_links.get(action.target_service, "") + ui_path}
            code, http_status, detail = failure
            cur.execute("INSERT INTO approval_exception (tenant_id, request_id, reason, status, http_status, detail, occurred_at, created_by, updated_by) "
                        "VALUES (%s,%s,%s,'OPEN',%s,%s,%s,%s,%s)", (tenant_id, r["id"], code, http_status, detail[:1000], now, actor.display[:255],
                                                                     actor.display[:255]))
            cur.execute("UPDATE approval_request SET status = 'EXECUTION_FAILED', executed_by = %s, updated_by = %s WHERE tenant_id = %s AND id = %s",
                        (actor.display[:255], actor.display[:255], tenant_id, r["id"]))
            r["status"] = "EXECUTION_FAILED"
            _history(cur, tenant_id, r["id"], "EXECUTION_FAILED", actor.display, f"{code}: {detail}")
            _audit(cur, tenant_id, r["id"], "UPDATE", actor.display, correlation, {"status": [before, "EXECUTION_FAILED"], "reason": code})
            _metric(cur, tenant_id, r["policy_id"], r["requested_at"], "failed_count")
            _event(cur, r, "ApprovalActionFailed", info, correlation, {"executedBy": actor.display, "error": f"{code}: {detail}"[:500],
                                                                       "httpStatus": http_status},
                   outcome="FAILURE", approval_status="APPROVED", severity="WARNING", reason=code)
            return {"approvalId": request_id, "status": "EXECUTION_FAILED", "reason": code, "httpStatus": http_status, "detail": detail}


def as_decimal(v: Any) -> Decimal:
    return v if isinstance(v, Decimal) else Decimal(str(v))
