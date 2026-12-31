"""Every tool call, from the agent's token to the evidence in the ledger.

    tool_request          one row per call: agent, tenant, tool version, redacted arguments and their hash, status
    authorization_check   ALLOW or DENY (append-only); a DENY also gets a tool_exception with the reason
    tool_attempt          each call to a domain service (a read tool retries once on a timeout, connection error or 5xx)
    tool_result           what each attempt returned: outcome, HTTP status, size, SHA-256 of the body (append-only)
    tool_metric           calls and failures per tool version per hour
    business_command      a proposal (PROPOSAL tools), with approval_binding: the hash of exactly what a person approves
    outbox_event          ToolCall*/Proposal* events -> Kafka (domain topic + audit-service)

Statuses of tool_request: AUTHORIZED -> SUCCEEDED | FAILED | PROPOSED | DUPLICATE, or DENIED.
Arguments are kept redacted (no secret-looking keys, long strings cut, at most 16 KB); results only as hash and size.
"""
from __future__ import annotations

import hashlib
import json
import logging
import time
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from functools import partial
from typing import Any, Awaitable, Callable

import anyio
import httpx
from mcp.server.auth.middleware.auth_context import get_access_token
from mcp.server.mcpserver.exceptions import ToolError

from .catalog import SERVERS, TOOLS_BY_KEY, ToolSpec
from .config import Settings
from .db import Database
from .downstream import DownstreamClient, DownstreamResponse, ExchangeError, TokenExchanger
from .outbox import add_event, canonical, iso, now_utc
from .registry import active_grant, resolve_tool, tenant
from .security import Actor

log = logging.getLogger(__name__)
SECRET_WORDS = ("token", "secret", "password", "authorization", "credential", "apikey", "api_key")
MAX_ARGS_BYTES = 16384


class Denied(ToolError):
    pass


def redact(value: Any) -> Any:
    if isinstance(value, dict):
        return {k: ("[REDACTED]" if any(w in str(k).lower() for w in SECRET_WORDS) else redact(v)) for k, v in value.items()}
    if isinstance(value, list):
        return [redact(v) for v in value[:100]]
    if isinstance(value, str) and len(value) > 2000:
        return value[:2000] + "...[cut]"
    return value


def sha(value: Any) -> bytes:
    return hashlib.sha256(canonical(value).encode()).digest()


def _uuid_or_none(v: str | None) -> uuid.UUID | None:
    try:
        return uuid.UUID(v) if v else None
    except ValueError:
        return None


def _clean_id(v: str | None) -> str | None:
    if not v:
        return None
    c = "".join(ch for ch in v if ch.isalnum() or ch in "._:-")[:64]
    return c or None


@dataclass
class Proposal:
    summary: str
    payload: dict[str, Any]
    rationale: str | None = None


@dataclass
class Call:
    spec: ToolSpec
    actor: Actor
    token: str = field(repr=False)
    tenant_id: str
    tenant_code: str
    invocation: uuid.UUID
    run: uuid.UUID
    correlation_id: str
    request_id: int
    tool: dict
    arguments: dict
    argument_hash: bytes
    started: float
    attempts: int = 0

    @property
    def agent(self) -> str:
        return self.actor.client_id or self.actor.subject

    def actor_info(self) -> dict:
        return {"type": "AI_AGENT", "subject": self.actor.subject, "clientId": self.actor.client_id, "issuer": self.actor.issuer}


class Gateway:
    def __init__(self, settings: Settings, db: Database, exchanger: TokenExchanger, downstream: DownstreamClient):
        self.s = settings
        self.db = db
        self.exchanger = exchanger
        self.downstream = downstream

    # ------------------------------------------------------------------ entry points used by the tools

    async def read(self, ctx, server: str, tool: str, args: dict, path: str, params: dict | None = None) -> Any:
        call = await self._begin(ctx, server, tool, args)
        resp = await self._fetch(call, path, params, final=True)
        return resp.body

    async def propose(self, ctx, server: str, tool: str, args: dict, request_key: str | None,
                      ground: Callable[["Gateway", Call], Awaitable[Proposal]]) -> dict:
        call = await self._begin(ctx, server, tool, args)
        if request_key:
            existing = await anyio.to_thread.run_sync(self._idempotency_claim, call, request_key)
            if existing is not None:
                return existing
        try:
            proposal = await ground(self, call)
        except ToolError as e:
            await anyio.to_thread.run_sync(partial(self._finish, call, "FAILED", outcome_event="ToolCallFailed", reason="INVALID_PROPOSAL",
                                                   detail=str(e), exception=False, release_key=request_key))
            raise
        except Exception:
            await anyio.to_thread.run_sync(partial(self._finish, call, "FAILED", outcome_event="ToolCallFailed", reason="INTERNAL_ERROR",
                                                   detail="unexpected error while checking the proposal", exception=True,
                                                   release_key=request_key))
            raise
        return await anyio.to_thread.run_sync(self._record_proposal, call, proposal, request_key)

    async def fetch(self, call: Call, path: str, params: dict | None = None) -> DownstreamResponse:
        """A read made while checking a proposal (recorded as an attempt of the proposal's call)."""
        return await self._fetch(call, path, params, final=False)

    # ------------------------------------------------------------------ begin: identify, record, authorize

    async def _begin(self, ctx, server: str, tool: str, args: dict) -> Call:
        at = get_access_token()
        if at is None or not at.claims:
            raise ToolError("UNAUTHENTICATED: no agent token")
        actor = Actor.from_claims(at.claims)
        if not actor.tenant_id:
            raise ToolError("NO_TENANT: agent identities must belong to a tenant (tenant_id claim)")
        try:
            raw_headers = ctx.headers if ctx is not None else None
        except (ValueError, LookupError, AttributeError):   # called outside an HTTP request (tests, stdio)
            raw_headers = None
        headers = {str(k).lower(): v for k, v in (raw_headers or {}).items()}
        invocation = uuid.uuid4()
        run = _uuid_or_none(headers.get("x-agent-run-id"))
        if run is None and headers.get("mcp-session-id"):
            run = uuid.uuid5(uuid.NAMESPACE_URL, "mcp-session:" + headers["mcp-session-id"])
        run = run or uuid.uuid4()
        corr = _clean_id(headers.get("x-correlation-id")) or str(invocation)
        spec = TOOLS_BY_KEY[(server, tool)]
        return await anyio.to_thread.run_sync(self._authorize, spec, actor, at.token, invocation, run, corr, args)

    def _authorize(self, spec: ToolSpec, actor: Actor, token: str, invocation: uuid.UUID, run: uuid.UUID, corr: str, args: dict) -> Call:
        red = redact(args)
        text = canonical(red)
        stored = red if len(text.encode()) <= MAX_ARGS_BYTES else {"truncated": True, "bytes": len(text.encode())}
        arg_hash = sha(args)
        now = now_utc()
        agent = actor.client_id or actor.subject
        with self.db.tx() as cur:
            t = tenant(cur, actor.tenant_id)
            if t is None:
                raise ToolError("TENANT_NOT_PROVISIONED: this tenant is not registered at the MCP gateway")
            tool = resolve_tool(cur, actor.tenant_id, spec.server, spec.name)
            if tool is None:
                raise ToolError(f"UNKNOWN_TOOL: {spec.server}.{spec.name} is not registered for this tenant")
            cur.execute("INSERT INTO tool_request (tenant_id, version_id, endpoint_id, invocation_uuid, agent_run_uuid, agent_client_id, "
                        "agent_subject, argument_hash, argument_ref, arguments, correlation_id, requested_at, status, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,NULL,%s,%s,%s,'AUTHORIZED',%s,%s)",
                        (actor.tenant_id, tool["version_id"], tool["endpoint_id"], invocation.bytes, run.bytes, agent[:255],
                         actor.subject[:255], arg_hash, json.dumps(stored, default=str), corr, now, agent[:255], agent[:255]))
            request_id = cur.lastrowid
            reason, message = None, None
            if t["status"] != "ACTIVE":
                reason, message = "TENANT_NOT_ACTIVE", f"tenant {t['tenant_code']} is {t['status']}"
            elif not actor.is_agent:
                reason, message = "NOT_AN_AGENT", "the caller does not have the ai-agent role"
            elif tool["tool_status"] != "ACTIVE" or tool["active_status"] != "ACTIVE" or tool["server_status"] != "ACTIVE":
                reason, message = "TOOL_DISABLED", f"{spec.server}.{spec.name} is switched off for this tenant"
            elif active_grant(cur, actor.tenant_id, agent, tool["tool_id"], now) is None:
                reason, message = "NO_GRANT", f"{agent} has no active grant for {spec.server}.{spec.name}"
            cur.execute("INSERT INTO authorization_check (tenant_id, request_id, policy_decision_uuid, outcome, checked_at, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,%s,%s)", (actor.tenant_id, request_id, uuid.uuid4().bytes, "DENY" if reason else "ALLOW",
                                                          now, "mcp-gateway", "mcp-gateway"))
            call = Call(spec=spec, actor=actor, token=token, tenant_id=actor.tenant_id, tenant_code=t["tenant_code"], invocation=invocation,
                        run=run, correlation_id=corr, request_id=request_id, tool=tool, arguments=stored, argument_hash=arg_hash,
                        started=time.monotonic())
            if reason:
                self._close(cur, call, "DENIED", failure=True)
                self._exception(cur, call, reason, message)
                self._event(cur, call, "ToolCallDenied", outcome="DENIED", severity="WARNING", reason=reason,
                            security={"decision": "DENY", "authorizationPolicy": f"mcp-grant:{spec.server}.{spec.name}", "failureCode": reason})
        if reason:
            raise Denied(f"DENIED [{reason}]: {message}")
        return call

    # ------------------------------------------------------------------ calls to the domain service

    async def _fetch(self, call: Call, path: str, params: dict | None, final: bool) -> DownstreamResponse:
        d = self.s.downstreams[call.spec.downstream or SERVERS[call.spec.server].downstream]
        try:
            token = await self.exchanger.exchange(call.token, d.audience)
        except ExchangeError as e:
            await anyio.to_thread.run_sync(partial(self._finish, call, "FAILED", outcome_event="ToolCallFailed",
                                                   reason="TOKEN_EXCHANGE_FAILED", detail=f"{e.status} {e.error}: {e.description}"[:1000],
                                                   exception=True))
            raise ToolError(f"TOKEN_EXCHANGE_FAILED: the gateway could not get a token for {d.service} on your behalf "
                            f"({e.error}). This is a configuration problem; tell an operator.")
        tries = 2 if call.spec.idempotent else 1
        resp: DownstreamResponse | None = None
        failure = None
        for _ in range(tries):
            call.attempts += 1
            attempt_id = await anyio.to_thread.run_sync(self._attempt_start, call)
            failure = None
            resp = None
            try:
                resp = await self.downstream.get(d, path, params, token, float(call.tool["timeout_seconds"]), call.correlation_id)
            except httpx.TimeoutException:
                failure = "TIMEOUT"
            except httpx.HTTPError:
                failure = "UNREACHABLE"
            if resp is not None:
                if resp.status >= 500:
                    failure = "SERVER_ERROR"
                elif resp.ok and final and len(resp.raw) > call.tool["max_result_bytes"]:
                    failure = "TOO_LARGE"
            outcome = failure or ("SUCCESS" if resp.ok else "CLIENT_ERROR")
            await anyio.to_thread.run_sync(self._attempt_end, call, attempt_id, outcome, resp)
            if failure in ("TIMEOUT", "UNREACHABLE", "SERVER_ERROR"):
                continue
            break
        service = d.service
        if failure == "TOO_LARGE":
            await anyio.to_thread.run_sync(partial(self._finish, call, "FAILED", outcome_event="ToolCallFailed", reason="RESULT_TOO_LARGE",
                                                   detail=f"{len(resp.raw)} bytes > limit {call.tool['max_result_bytes']}", exception=True))
            raise ToolError(f"RESULT_TOO_LARGE: the answer is {len(resp.raw)} bytes, over this tool's limit of "
                            f"{call.tool['max_result_bytes']}. Narrow the filters or ask for a smaller page.")
        if failure:
            reason = "DOWNSTREAM_UNAVAILABLE" if failure in ("TIMEOUT", "UNREACHABLE") else "DOWNSTREAM_ERROR"
            await anyio.to_thread.run_sync(partial(self._finish, call, "FAILED", outcome_event="ToolCallFailed", reason=reason,
                                                   detail=f"{service}: {failure} after {call.attempts} attempt(s)", exception=True))
            raise ToolError(f"{reason}: {service} did not answer ({failure.lower().replace('_', ' ')}). Try again later.")
        assert resp is not None
        if not resp.ok:
            refused = resp.status in (401, 403)
            reason = "DOWNSTREAM_REFUSED" if refused else "DOWNSTREAM_REJECTED"
            if final or refused:
                await anyio.to_thread.run_sync(partial(self._finish, call, "FAILED", outcome_event="ToolCallFailed", reason=reason,
                                                       detail=f"{service} {resp.status}: {resp.problem()}"[:1000], exception=refused))
                raise ToolError(f"{service} answered {resp.status}: {resp.problem()}")
            return resp
        if final:
            await anyio.to_thread.run_sync(partial(self._finish, call, "SUCCEEDED", outcome_event="ToolCallSucceeded",
                                                   http_status=resp.status, result_bytes=len(resp.raw)))
        return resp

    def _attempt_start(self, call: Call) -> int:
        with self.db.tx() as cur:
            cur.execute("INSERT INTO tool_attempt (tenant_id, request_id, attempt_no, started_at, status, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,'RUNNING','mcp-gateway','mcp-gateway')", (call.tenant_id, call.request_id, call.attempts, now_utc()))
            return cur.lastrowid

    def _attempt_end(self, call: Call, attempt_id: int, outcome: str, resp: DownstreamResponse | None) -> None:
        now = now_utc()
        raw = resp.raw if resp is not None else b""
        with self.db.tx() as cur:
            cur.execute("UPDATE tool_attempt SET finished_at = %s, status = %s, row_version = row_version + 1 WHERE tenant_id = %s AND id = %s",
                        (now, "SUCCEEDED" if outcome == "SUCCESS" else "FAILED", call.tenant_id, attempt_id))
            cur.execute("INSERT INTO tool_result (tenant_id, attempt_id, outcome, result_hash, result_ref, result_bytes, http_status, received_at, "
                        "created_by, updated_by) VALUES (%s,%s,%s,%s,NULL,%s,%s,%s,'mcp-gateway','mcp-gateway')",
                        (call.tenant_id, attempt_id, outcome, hashlib.sha256(raw).digest(), len(raw),
                         resp.status if resp is not None else None, now))

    # ------------------------------------------------------------------ proposals

    def _idempotency_claim(self, call: Call, key: str) -> dict | None:
        """None: go ahead (key claimed). A dict: the receipt of the proposal this key already made."""
        subject = hashlib.sha256(call.agent.encode()).digest()
        now = now_utc()
        with self.db.tx() as cur:
            cur.execute("SELECT request_hash, state, response_resource_id FROM idempotency_request WHERE tenant_id = %s AND client_subject_hash = %s "
                        "AND operation_code = %s AND request_key = %s FOR UPDATE", (call.tenant_id, subject, call.spec.name, key))
            row = cur.fetchone()
            if row and bytes(row["request_hash"]) == call.argument_hash and row["state"] == "COMPLETED":
                cur.execute("SELECT * FROM business_command WHERE tenant_id = %s AND id = %s", (call.tenant_id, row["response_resource_id"]))
                cmd = cur.fetchone()
                self._close(cur, call, "DUPLICATE", failure=False)
                self._event(cur, call, "ToolCallSucceeded", outcome="SUCCESS", reason="IDEMPOTENT_REPLAY",
                            extra={"proposalId": str(uuid.UUID(bytes=bytes(cmd["command_uuid"])))})
                return self._receipt(cur, call.tenant_id, cmd, replay=True)
            if row:
                self._close(cur, call, "FAILED", failure=True)
                reason = "IDEMPOTENCY_KEY_REUSED" if bytes(row["request_hash"]) != call.argument_hash else "IDEMPOTENCY_IN_PROGRESS"
                self._exception(cur, call, reason, "request_key " + key)
                self._event(cur, call, "ToolCallFailed", outcome="FAILURE", severity="WARNING", reason=reason)
            elif cur.execute("INSERT IGNORE INTO idempotency_request (tenant_id, client_subject_hash, operation_code, request_key, request_hash, state, "
                             "created_at, expires_at) VALUES (%s,%s,%s,%s,%s,'IN_PROGRESS',%s,%s)",
                             (call.tenant_id, subject, call.spec.name, key, call.argument_hash, now, now + timedelta(hours=24))):
                return None
            else:                    # the same call arrived twice in one moment: the other one goes on
                self._close(cur, call, "FAILED", failure=True)
                self._exception(cur, call, "IDEMPOTENCY_IN_PROGRESS", "request_key " + key)
                self._event(cur, call, "ToolCallFailed", outcome="FAILURE", severity="WARNING", reason="IDEMPOTENCY_IN_PROGRESS")
        if row and bytes(row["request_hash"]) != call.argument_hash:
            raise ToolError("IDEMPOTENCY_KEY_REUSED: this request_key was already used for different arguments; use a new key")
        raise ToolError("IDEMPOTENCY_IN_PROGRESS: a call with this request_key is still being recorded; retry in a moment")

    def _record_proposal(self, call: Call, p: Proposal, request_key: str | None) -> dict:
        spec = call.spec
        command = uuid.uuid4()
        approval = uuid.uuid4()
        now = now_utc()
        expires = now + timedelta(hours=self.s.proposal_ttl_hours)
        action = {"commandType": spec.command_type, "targetService": spec.target_service, "tenantId": call.tenant_id, "payload": p.payload}
        action_hash = sha(action)
        with self.db.tx() as cur:
            cur.execute("INSERT INTO business_command (tenant_id, request_id, command_uuid, target_service, command_type, agent_client_id, summary, "
                        "rationale, payload, status, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,'PENDING_APPROVAL',%s,%s)",
                        (call.tenant_id, call.request_id, command.bytes, spec.target_service, spec.command_type, call.agent[:255], p.summary[:500],
                         (p.rationale or None) and p.rationale[:2000], json.dumps(p.payload, default=str), call.agent[:255], call.agent[:255]))
            command_id = cur.lastrowid
            cur.execute("INSERT INTO approval_binding (tenant_id, request_id, approval_uuid, action_hash, expires_at, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,'mcp-gateway','mcp-gateway')", (call.tenant_id, call.request_id, approval.bytes, action_hash, expires))
            call.attempts += 1
            cur.execute("INSERT INTO tool_attempt (tenant_id, request_id, attempt_no, started_at, finished_at, status, created_by, updated_by) "
                        "VALUES (%s,%s,%s,%s,%s,'SUCCEEDED','mcp-gateway','mcp-gateway')", (call.tenant_id, call.request_id, call.attempts, now, now))
            attempt_id = cur.lastrowid
            cur.execute("SELECT * FROM business_command WHERE tenant_id = %s AND id = %s", (call.tenant_id, command_id))
            cmd = cur.fetchone()
            receipt = self._receipt(cur, call.tenant_id, cmd)
            body = canonical(receipt).encode()
            cur.execute("INSERT INTO tool_result (tenant_id, attempt_id, outcome, result_hash, result_ref, result_bytes, http_status, received_at, "
                        "created_by, updated_by) VALUES (%s,%s,'PROPOSED',%s,%s,%s,NULL,%s,'mcp-gateway','mcp-gateway')",
                        (call.tenant_id, attempt_id, hashlib.sha256(body).digest(), f"business_command:{command}", len(body), now))
            if request_key:
                cur.execute("UPDATE idempotency_request SET state = 'COMPLETED', response_status = 201, response_resource_id = %s WHERE tenant_id = %s "
                            "AND client_subject_hash = %s AND operation_code = %s AND request_key = %s",
                            (command_id, call.tenant_id, hashlib.sha256(call.agent.encode()).digest(), spec.name, request_key))
            self._close(cur, call, "PROPOSED", failure=False)
            ai = {"approvalRequired": True, "approvalId": str(approval), "approvalStatus": "PENDING"}
            self._event(cur, call, "ToolCallSucceeded", outcome="SUCCESS", ai_extra=ai, extra={"proposalId": str(command)})
            add_event(cur, tenant_id=call.tenant_id, aggregate_type="BusinessCommand", aggregate_id=command_id, aggregate_version=0,
                      event_type="ProposalCreated", actor=call.actor_info(), correlation_id=call.correlation_id,
                      payload={"action": "proposal.create", "key": str(command), "status": "PENDING_APPROVAL", "commandType": spec.command_type,
                               "targetService": spec.target_service, "summary": p.summary, "rationale": p.rationale, "payload": p.payload,
                               "approvalId": str(approval), "actionHash": action_hash.hex(), "expiresAt": iso(expires),
                               "invocationId": str(call.invocation), "agentClientId": call.agent, "agentRunId": str(call.run)},
                      audit={"category": "AI", "action": "proposal.create", "resourceType": "Proposal", "outcome": "PENDING",
                             "metadata": {"commandType": spec.command_type, "targetService": spec.target_service, "summary": p.summary[:300],
                                          "expiresAt": iso(expires), "tool": f"{spec.server}.{spec.name}"},
                             "ai": self._ai(call, ai)})
        return receipt

    def _receipt(self, cur, tenant_id: str, cmd: dict, replay: bool = False) -> dict:
        cur.execute("SELECT approval_uuid, action_hash, expires_at FROM approval_binding WHERE tenant_id = %s AND request_id = %s",
                    (tenant_id, cmd["request_id"]))
        b = cur.fetchone()
        out = {"proposalId": str(uuid.UUID(bytes=bytes(cmd["command_uuid"]))), "status": cmd["status"], "commandType": cmd["command_type"],
               "targetService": cmd["target_service"], "summary": cmd["summary"],
               "approvalId": str(uuid.UUID(bytes=bytes(b["approval_uuid"]))), "actionHash": bytes(b["action_hash"]).hex(),
               "expiresAt": iso(b["expires_at"]),
               "note": "Recorded for a person to approve or reject. Nothing has changed in " + cmd["target_service"] + " yet."}
        if replay:
            out["replayed"] = True
        return out

    # ------------------------------------------------------------------ closing a call

    def _finish(self, call: Call, status: str, *, outcome_event: str, reason: str | None = None, detail: str | None = None,
                exception: bool = False, http_status: int | None = None, result_bytes: int | None = None,
                release_key: str | None = None) -> None:
        with self.db.tx() as cur:
            self._close(cur, call, status, failure=status != "SUCCEEDED")
            if exception and reason:
                self._exception(cur, call, reason, detail)
            if release_key:
                cur.execute("DELETE FROM idempotency_request WHERE tenant_id = %s AND client_subject_hash = %s AND operation_code = %s "
                            "AND request_key = %s AND state = 'IN_PROGRESS'",
                            (call.tenant_id, hashlib.sha256(call.agent.encode()).digest(), call.spec.name, release_key))
            outcome = "SUCCESS" if status == "SUCCEEDED" else ("ERROR" if exception else "FAILURE")
            self._event(cur, call, outcome_event, outcome=outcome, severity="INFO" if outcome == "SUCCESS" else "WARNING", reason=reason,
                        extra={"httpStatus": http_status, "resultBytes": result_bytes, "detail": detail})

    def _close(self, cur, call: Call, status: str, failure: bool) -> None:
        now = now_utc()
        ms = int((time.monotonic() - call.started) * 1000)
        cur.execute("UPDATE tool_request SET status = %s, finished_at = %s, duration_ms = %s, updated_by = %s, row_version = row_version + 1 "
                    "WHERE tenant_id = %s AND id = %s", (status, now, ms, call.agent[:255], call.tenant_id, call.request_id))
        bucket = now.replace(minute=0, second=0, microsecond=0)
        cur.execute("INSERT INTO tool_metric (tenant_id, version_id, bucket_start, call_count, failure_count, created_by, updated_by) "
                    "VALUES (%s,%s,%s,1,%s,'mcp-gateway','mcp-gateway') ON DUPLICATE KEY UPDATE call_count = call_count + 1, "
                    "failure_count = failure_count + VALUES(failure_count), row_version = row_version + 1",
                    (call.tenant_id, call.tool["version_id"], bucket, 1 if failure else 0))

    def _exception(self, cur, call: Call, reason: str, detail: str | None) -> None:
        cur.execute("INSERT INTO tool_exception (tenant_id, request_id, reason, status, evidence_ref, detail, created_by, updated_by) "
                    "VALUES (%s,%s,%s,'OPEN',%s,%s,'mcp-gateway','mcp-gateway')",
                    (call.tenant_id, call.request_id, reason[:64], f"tool_request:{call.invocation}", (detail or "")[:1000] or None))

    def _ai(self, call: Call, extra: dict | None = None) -> dict:
        ai = {"agentId": call.agent[:128], "executionId": str(call.run), "toolName": f"{call.spec.server}.{call.spec.name}"[:128],
              "approvalRequired": call.spec.approval_required,
              "approvalStatus": "PENDING" if call.spec.approval_required else "NOT_REQUIRED"}
        ai.update(extra or {})
        return ai

    def _event(self, cur, call: Call, event_type: str, *, outcome: str, severity: str = "INFO", reason: str | None = None,
               security: dict | None = None, ai_extra: dict | None = None, extra: dict | None = None) -> None:
        meta = {"server": call.spec.server, "tool": call.spec.name, "toolVersion": call.tool["version"], "effect": call.spec.effect,
                "invocationId": str(call.invocation), "durationMs": int((time.monotonic() - call.started) * 1000)}
        meta.update({k: v for k, v in (extra or {}).items() if v is not None})
        if reason:
            meta["reason"] = reason
        add_event(cur, tenant_id=call.tenant_id, aggregate_type="ToolRequest", aggregate_id=call.request_id, aggregate_version=1,
                  event_type=event_type, actor=call.actor_info(), correlation_id=call.correlation_id,
                  payload={"action": f"tool.call", "key": str(call.invocation), "status": event_type, "server": call.spec.server,
                           "tool": call.spec.name, "agentClientId": call.agent, "agentRunId": str(call.run)},
                  audit={"category": "AI", "action": f"mcp.{call.spec.server}.{call.spec.name}", "resourceType": "McpTool",
                         "outcome": outcome, "severity": severity, "reasonCode": reason, "metadata": meta,
                         "security": security, "ai": self._ai(call, ai_extra)})


# ---------------------------------------------------------------------- proposals: decisions outside the MCP call path

def withdraw_proposal(db: Database, tenant_id: str, proposal_id: str, actor: Actor, note: str | None) -> dict:
    return _decide(db, tenant_id, proposal_id, "WITHDRAWN", actor.display, note, actor_info={
        "type": actor.actor_type, "subject": actor.subject, "clientId": actor.client_id, "issuer": actor.issuer})


def withdraw_run_proposal(db: Database, tenant_id: str, proposal_id: str) -> dict:
    return _decide(db, tenant_id, proposal_id, "WITHDRAWN", "agent-runtime", "the run that proposed it was cancelled",
                   actor_info={"type": "SYSTEM", "subject": "agent-runtime"})


def expire_proposals(db: Database) -> int:
    with db.tx() as cur:
        cur.execute("SELECT c.tenant_id, c.command_uuid FROM business_command c JOIN approval_binding b ON b.tenant_id = c.tenant_id "
                    "AND b.request_id = c.request_id WHERE c.status = 'PENDING_APPROVAL' AND b.expires_at <= UTC_TIMESTAMP(6) LIMIT 200")
        rows = list(cur.fetchall())
    for r in rows:
        try:
            _decide(db, r["tenant_id"], str(uuid.UUID(bytes=bytes(r["command_uuid"]))), "EXPIRED", "mcp-gateway",
                    "not decided before the approval window closed", actor_info={"type": "SYSTEM", "subject": "mcp-gateway"})
        except ProposalStateError:
            pass
    return len(rows)


class ProposalStateError(Exception):
    def __init__(self, status: int, code: str, message: str):
        super().__init__(message)
        self.status = status
        self.code = code


def _decide(db: Database, tenant_id: str, proposal_id: str, new_status: str, by: str, note: str | None, actor_info: dict) -> dict:
    pid = _uuid_or_none(proposal_id)
    if pid is None:
        raise ProposalStateError(404, "PROPOSAL_NOT_FOUND", "No such proposal")
    now = now_utc()
    with db.tx() as cur:
        cur.execute("SELECT c.*, r.agent_run_uuid, b.approval_uuid FROM business_command c JOIN tool_request r ON r.tenant_id = c.tenant_id "
                    "AND r.id = c.request_id JOIN approval_binding b ON b.tenant_id = c.tenant_id AND b.request_id = c.request_id "
                    "WHERE c.tenant_id = %s AND c.command_uuid = %s FOR UPDATE OF c", (tenant_id, pid.bytes))
        cmd = cur.fetchone()
        if cmd is None:
            raise ProposalStateError(404, "PROPOSAL_NOT_FOUND", "No such proposal")
        if cmd["status"] != "PENDING_APPROVAL":
            raise ProposalStateError(409, "PROPOSAL_ALREADY_DECIDED", f"The proposal is {cmd['status']}, not PENDING_APPROVAL")
        cur.execute("UPDATE business_command SET status = %s, decided_at = %s, decided_by = %s, decision_note = %s, updated_by = %s, "
                    "row_version = row_version + 1 WHERE tenant_id = %s AND id = %s",
                    (new_status, now, by[:255], (note or None) and note[:500], by[:255], tenant_id, cmd["id"]))
        cur.execute("INSERT INTO business_audit (tenant_id, entity_type, entity_id, operation, actor_subject, correlation_id, changed_fields) "
                    "VALUES (%s,'BusinessCommand',%s,'UPDATE',%s,%s,%s)",
                    (tenant_id, cmd["id"], by[:255], str(pid), json.dumps({"status": [cmd["status"], new_status], "note": note})))
        event = "ProposalWithdrawn" if new_status == "WITHDRAWN" else "ProposalExpired"
        add_event(cur, tenant_id=tenant_id, aggregate_type="BusinessCommand", aggregate_id=cmd["id"], aggregate_version=cmd["row_version"] + 1,
                  event_type=event, actor=actor_info, correlation_id=str(pid),
                  payload={"action": "proposal." + new_status.lower(), "key": str(pid), "status": new_status, "note": note,
                           "commandType": cmd["command_type"], "agentClientId": cmd["agent_client_id"]},
                  audit={"category": "AI", "action": "proposal." + new_status.lower(), "resourceType": "Proposal", "outcome": "SUCCESS",
                         "metadata": {"commandType": cmd["command_type"], "agentClientId": cmd["agent_client_id"], "note": note},
                         "ai": {"agentId": cmd["agent_client_id"][:128], "executionId": str(uuid.UUID(bytes=bytes(cmd["agent_run_uuid"]))),
                                "approvalRequired": True, "approvalId": str(uuid.UUID(bytes=bytes(cmd["approval_uuid"])))}})
        return {"proposalId": str(pid), "status": new_status, "decidedAt": iso(now), "decidedBy": by}
