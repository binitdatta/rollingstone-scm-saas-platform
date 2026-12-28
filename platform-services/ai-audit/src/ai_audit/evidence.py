"""AI evidence: one audit envelope of scm.audit.events.v1 in, evidence rows and one hash-chain entry out.

Only events of the four AI services that name a run are kept (agent-runtime, llm-gateway, mcp-gateway, approval-inbox;
the run is ai.executionId, or metadata.agentRunId in older llm-gateway events). In one transaction, per event:

  1. the tenant's chain row is locked (so a tenant's entries get consecutive numbers, in the order they arrive);
  2. a duplicate (same eventId: Kafka redelivery, producer retry) changes nothing;
  3. the run's trace is found or opened, and the span the event belongs to (the run itself, one model call, one tool call,
     one approval) is opened, extended or closed;
  4. audit_event keeps the envelope as received, minus secret-looking fields (evidence), with content_hash =
     SHA-256 of its canonical JSON (as MySQL returns it, so a later Verify reads exactly what was hashed);
  5. what it says goes into model_event, tool_event, policy_event (a refusal), approval_event or business_effect;
  6. chain_entry: entry_hash = SHA-256(previous entry hash | content hash | sequence number | event id). Changing,
     removing or reordering any event afterwards breaks every later link;
  7. the trace's totals and the hourly metric move on.

Prompts and responses never reach this service: the producers send only hashes, ids, statuses and counts.
"""
from __future__ import annotations

import hashlib
import json
import logging
import re
import uuid
from datetime import datetime, timedelta, timezone
from decimal import Decimal, InvalidOperation
from typing import Any

from .db import Database
from .outbox import canonical, now_utc

log = logging.getLogger(__name__)
AI_SOURCES = ("agent-runtime", "llm-gateway", "mcp-gateway", "approval-inbox")
CHAIN_CODE = "AI-EVIDENCE"
GENESIS = bytes(32)
SYSTEM = "ai-audit"
FINAL_RUN_EVENTS = {"AgentRunCompleted", "AgentRunFailed", "AgentRunCancelled", "AgentRunTimedOut"}
FINAL_APPROVAL_EVENTS = {"ProposalWithdrawn", "ProposalExpired", "ApprovalRequestRejected", "ApprovalRequestExpired",
                         "ApprovalRequestCancelled", "ApprovalActionExecuted", "ApprovalActionFailed"}
EFFECT_EVENTS = {"ApprovalActionExecuted", "ApprovalActionFailed"}
_SECRET_KEYS = {"password", "passwd", "secret", "clientsecret", "token", "accesstoken", "refreshtoken", "idtoken", "bearertoken",
                "credential", "credentials", "apikey", "authorization", "cookie"}


class Rejected(Exception):
    """The event cannot be kept (e.g. its tenant is unknown here). Counted, logged, and the intake moves on."""


# ------------------------------------------------------------------------------------------------ helpers
def redact(value: Any) -> Any:
    """Mask fields named like a secret (producers must never send one; this is the safety net, as in audit-service)."""
    if isinstance(value, dict):
        return {k: ("***" if re.sub(r"[^a-z]", "", str(k).lower()) in _SECRET_KEYS and v not in (None, "") else redact(v))
                for k, v in value.items()}
    if isinstance(value, list):
        return [redact(v) for v in value]
    return value


def sha256(data: bytes) -> bytes:
    return hashlib.sha256(data).digest()


def content_hash(evidence_json: str) -> bytes:
    """The hash of an event's evidence, from the JSON text MySQL returns for it (key order and number format normalized)."""
    return sha256(canonical(json.loads(evidence_json)).encode("utf-8"))


def entry_hash(previous: bytes, content: bytes, sequence: int, event_uuid: bytes) -> bytes:
    return sha256(previous + content + sequence.to_bytes(8, "big") + event_uuid)


def _uuid(v: Any) -> uuid.UUID | None:
    try:
        return uuid.UUID(str(v)) if v not in (None, "") else None
    except ValueError:
        return None


def _hex32(v: Any) -> bytes | None:
    return bytes.fromhex(v) if isinstance(v, str) and re.fullmatch(r"[0-9a-f]{64}", v) else None


def _ts(v: Any) -> datetime | None:
    if not isinstance(v, str):
        return None
    try:
        d = datetime.fromisoformat(v.replace("Z", "+00:00"))
    except ValueError:
        return None
    return (d.astimezone(timezone.utc) if d.tzinfo else d.replace(tzinfo=timezone.utc)).replace(tzinfo=None)


def _int(v: Any) -> int | None:
    try:
        return int(v) if v not in (None, "") else None
    except (TypeError, ValueError):
        return None


def _dec(v: Any) -> Decimal | None:
    try:
        return Decimal(str(v)).quantize(Decimal("0.000001")) if v not in (None, "") else None
    except (InvalidOperation, ValueError):
        return None


def _cut(v: Any, n: int) -> str | None:
    return None if v in (None, "") else str(v)[:n]


def run_of(env: dict) -> uuid.UUID | None:
    ai = env.get("ai") or {}
    meta = env.get("metadata") or {}
    return _uuid(ai.get("executionId")) or _uuid(meta.get("agentRunId")) or _uuid(meta.get("runId"))


def kind_of(src: str, etype: str) -> str:
    """What an event is about: RUN, SCHEDULE, MODEL, TOOL, APPROVAL or EFFECT."""
    if src == "agent-runtime":
        return "SCHEDULE" if etype.startswith("AgentSchedule") else "RUN"
    if src == "llm-gateway":
        return "MODEL"
    if src == "mcp-gateway":
        return "APPROVAL" if etype.startswith("Proposal") else "TOOL"
    return "EFFECT" if etype in EFFECT_EVENTS else "APPROVAL"


def short(etype: str) -> str:
    """ApprovalRequestApproved -> APPROVED, ProposalCreated -> PROPOSED, ApprovalStageCompleted -> STAGE_COMPLETED."""
    if etype == "ProposalCreated":
        return "PROPOSED"
    t = re.sub(r"^(AgentRun|AgentSchedule|ApprovalRequest|ApprovalAction|Approval|Proposal|ModelCall|ToolCall)", "", etype) or etype
    return re.sub(r"(?<!^)([A-Z])", r"_\1", t).upper()


# ------------------------------------------------------------------------------------------------ intake
def ingest(db: Database, raw: bytes | str, received_at: datetime | None = None) -> str:
    """One message of scm.audit.events.v1. Returns what happened (for logs and tests); raises Rejected when it is AI evidence
    that cannot be kept here, and anything else when it should be tried again."""
    try:
        env = json.loads(raw)
    except (ValueError, TypeError):
        return "ignored: not JSON"
    if not isinstance(env, dict):
        return "ignored: not an object"
    src = ((env.get("source") or {}).get("service")) or ""
    etype = str(env.get("eventType") or "")
    if src not in AI_SOURCES:
        return "ignored: not an AI service"
    if not isinstance(env.get("ai"), dict):
        return "ignored: no ai block"
    event_id, tenant, run = _uuid(env.get("eventId")), env.get("tenantId"), run_of(env)
    if event_id is None or not etype:
        return "ignored: no event id or type"
    if not tenant:
        return "ignored: no tenant"
    if run is None:
        return "ignored: names no run"
    occurred = _ts(env.get("occurredAt")) or now_utc()
    with db.tx() as cur:
        cur.execute("SELECT status FROM tenant_registry WHERE tenant_id = %s", (tenant,))
        t = cur.fetchone()
        if t is None:
            raise Rejected(f"tenant {tenant} is not registered here")
        chain = _lock_chain(cur, tenant)
        cur.execute("SELECT id FROM audit_event WHERE tenant_id = %s AND event_uuid = %s", (tenant, event_id.bytes))
        if cur.fetchone():
            return "duplicate"
        source_id = _source(cur, tenant, src)
        trace = _trace(cur, tenant, run, occurred)
        kind = kind_of(src, etype)
        span_key = _span(cur, tenant, trace, env, src, etype, kind, occurred)
        cur.execute("SELECT CAST(%s AS JSON) AS j", (json.dumps(redact(env), ensure_ascii=False, default=str),))
        evidence = cur.fetchone()["j"]
        chash = content_hash(evidence)
        actor = env.get("actor") or {}
        res = env.get("resource") or {}
        cur.execute("INSERT INTO audit_event (tenant_id, source_id, trace_id, event_uuid, event_type, occurred_at, received_at, content_hash, "
                    "category, action, outcome, severity, reason_code, actor_type, actor_client_id, resource_type, resource_id, correlation_id, "
                    "span_key, evidence, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                    (tenant, source_id, trace["id"], event_id.bytes, etype[:100], occurred, received_at or now_utc(), chash,
                     _cut(env.get("category"), 32) or "AI", _cut(env.get("action"), 160) or etype[:160], _cut(env.get("outcome"), 16) or "SUCCESS",
                     _cut(env.get("severity"), 16) or "INFO", _cut(env.get("reasonCode"), 128), _cut(actor.get("type"), 16) or "SYSTEM",
                     _cut(actor.get("clientId") or actor.get("subject"), 255), _cut(res.get("type"), 64), _cut(res.get("id"), 128),
                     _cut(env.get("correlationId"), 128), span_key, evidence, SYSTEM, SYSTEM))
        eid = cur.lastrowid
        counts = _details(cur, tenant, eid, env, src, etype, kind)
        seq = chain["head_sequence"] + 1
        ehash = entry_hash(bytes(chain["head_hash"]), chash, seq, event_id.bytes)
        cur.execute("INSERT INTO chain_entry (tenant_id, chain_id, event_id, sequence_no, previous_hash, entry_hash, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s,%s)", (tenant, chain["id"], eid, seq, bytes(chain["head_hash"]), ehash, SYSTEM, SYSTEM))
        cur.execute("UPDATE audit_chain SET head_sequence = %s, head_hash = %s, row_version = row_version + 1, updated_by = %s "
                    "WHERE tenant_id = %s AND id = %s", (seq, ehash, SYSTEM, tenant, chain["id"]))
        _totals(cur, tenant, trace, env, src, etype, kind, occurred, counts)
        _metric(cur, tenant, source_id, occurred, accepted=True)
    return f"{src} {etype} -> run {str(run)[:8]} #{seq}"


def _lock_chain(cur, tenant: str) -> dict:
    sql = "SELECT id, head_sequence, head_hash FROM audit_chain WHERE tenant_id = %s AND chain_code = %s FOR UPDATE"
    cur.execute(sql, (tenant, CHAIN_CODE))
    c = cur.fetchone()
    if c is None:
        cur.execute("INSERT IGNORE INTO audit_chain (tenant_id, chain_code, scope_code, head_sequence, head_hash, created_by, updated_by) "
                    "VALUES (%s,%s,'TENANT',0,%s,%s,%s)", (tenant, CHAIN_CODE, GENESIS, SYSTEM, SYSTEM))
        cur.execute(sql, (tenant, CHAIN_CODE))
        c = cur.fetchone()
    return c


def _source(cur, tenant: str, src: str) -> int:
    cur.execute("SELECT id FROM audit_source WHERE tenant_id = %s AND source_code = %s", (tenant, src))
    r = cur.fetchone()
    if r:
        return r["id"]
    cur.execute("INSERT INTO audit_source (tenant_id, source_code, domain_code, created_by, updated_by) VALUES (%s,%s,'AI',%s,%s)",
                (tenant, src, SYSTEM, SYSTEM))
    return cur.lastrowid


def _trace(cur, tenant: str, run: uuid.UUID, occurred: datetime) -> dict:
    sql = "SELECT * FROM execution_trace WHERE tenant_id = %s AND run_uuid = %s FOR UPDATE"
    cur.execute(sql, (tenant, run.bytes))
    t = cur.fetchone()
    if t is None:
        trace_uuid = uuid.uuid5(uuid.NAMESPACE_URL, "ai-audit:trace:" + str(run))
        cur.execute("INSERT INTO execution_trace (tenant_id, trace_uuid, run_uuid, started_at, last_event_at, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s)", (tenant, trace_uuid.bytes, run.bytes, occurred, occurred, SYSTEM, SYSTEM))
        cur.execute(sql, (tenant, run.bytes))
        t = cur.fetchone()
    return t


# ------------------------------------------------------------------------------------------------ spans
def _span_spec(env: dict, src: str, etype: str, kind: str, occurred: datetime) -> tuple[str, str, datetime, datetime | None, str, str | None]:
    """(span key, operation, started, ended, status, detail) of the span this event belongs to."""
    ai, meta = env.get("ai") or {}, env.get("metadata") or {}
    res = env.get("resource") or {}
    if kind == "RUN":
        ended = occurred if etype in FINAL_RUN_EVENTS else None
        return "run", "agent run", occurred, ended, str(meta.get("status") or short(etype)), _cut(meta.get("taskTitle"), 500)
    if kind == "SCHEDULE":
        return "schedule", "started by a schedule", occurred, occurred, str(meta.get("outcome") or short(etype)), _cut(meta.get("scheduleName"), 500)
    if kind == "MODEL":
        rid = meta.get("requestId") or res.get("id") or env.get("eventId")
        ms = _int(meta.get("latencyMs")) or 0
        model = meta.get("servedModel") or meta.get("model") or ai.get("modelName") or ai.get("model") or "?"
        detail = f"{model} · {meta.get('inputTokens', ai.get('inputTokens', 0))} in / {meta.get('outputTokens', ai.get('outputTokens', 0))} out tokens"
        return f"model:{rid}"[:100], "model call", occurred - timedelta(milliseconds=ms), occurred, str(meta.get("status") or short(etype)), detail
    if kind == "TOOL":
        inv = meta.get("invocationId") or res.get("id") or env.get("eventId")
        ms = _int(meta.get("durationMs")) or 0
        status = short(etype) + (f" {env.get('reasonCode')}" if env.get("reasonCode") else "")
        return f"tool:{inv}"[:100], "tool call", occurred - timedelta(milliseconds=ms), occurred, status, _cut(ai.get("toolName") or env.get("action"), 500)
    approval = ai.get("approvalId") or meta.get("proposalId") or res.get("id")
    ended = occurred if etype in FINAL_APPROVAL_EVENTS else None
    status = short(etype) + (f" {env.get('reasonCode')}" if env.get("outcome") == "FAILURE" and env.get("reasonCode") else "")
    return f"approval:{approval}"[:100], "approval", occurred, ended, status, _cut(meta.get("summary") or meta.get("commandType"), 500)


def _span(cur, tenant: str, trace: dict, env: dict, src: str, etype: str, kind: str, occurred: datetime) -> str:
    key, op, started, ended, status, detail = _span_spec(env, src, etype, kind, occurred)
    root = _open_span(cur, tenant, trace["id"], "run", "agent run", "agent-runtime", occurred, None, None, "SEEN", None) if key != "run" else None
    _open_span(cur, tenant, trace["id"], key, op, src, started, ended, root, status[:64], detail)
    return key


def _open_span(cur, tenant: str, trace_id: int, key: str, op: str, service: str, started: datetime, ended: datetime | None,
               parent: int | None, status: str, detail: str | None) -> int:
    """Open the span, or extend it: the earliest start, the latest end, the latest status (events may arrive out of order)."""
    cur.execute("SELECT id, started_at, ended_at, status FROM trace_span WHERE tenant_id = %s AND trace_id = %s AND span_key = %s FOR UPDATE",
                (tenant, trace_id, key))
    s = cur.fetchone()
    if s is None:
        cur.execute("INSERT INTO trace_span (tenant_id, trace_id, span_key, parent_span_id, operation, service, detail, started_at, ended_at, "
                    "status, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                    (tenant, trace_id, key, parent, op, service, detail, started, ended, status, SYSTEM, SYSTEM))
        return cur.lastrowid
    if status == "SEEN":                     # only touched as the parent of another span
        return s["id"]
    new_start = min(s["started_at"], started)
    new_end = max(x for x in (s["ended_at"], ended) if x) if (s["ended_at"] or ended) else None
    if new_end and new_end < new_start:
        new_end = new_start
    cur.execute("UPDATE trace_span SET started_at = %s, ended_at = %s, status = %s, detail = COALESCE(%s, detail), "
                "row_version = row_version + 1, updated_by = %s WHERE tenant_id = %s AND id = %s",
                (new_start, new_end, status, detail, SYSTEM, tenant, s["id"]))
    return s["id"]


# ------------------------------------------------------------------------------------------------ details
def _details(cur, tenant: str, eid: int, env: dict, src: str, etype: str, kind: str) -> dict[str, int]:
    """The typed evidence rows. Returns the counter increments of the trace."""
    ai, meta, res = env.get("ai") or {}, env.get("metadata") or {}, env.get("resource") or {}
    sec = env.get("security") or {}
    out = {"model_calls": 0, "tool_calls": 0, "denials": 0, "approvals": 0, "effects": 0, "input_tokens": 0, "output_tokens": 0}
    cost = None
    if kind == "MODEL":
        rid = _uuid(meta.get("requestId")) or _uuid(res.get("id")) or _uuid(env.get("eventId"))
        tin = _int(meta.get("inputTokens")) or _int(ai.get("inputTokens")) or 0
        tout = _int(meta.get("outputTokens")) or _int(ai.get("outputTokens")) or 0
        cost = _dec(meta.get("costUsd")) if meta.get("costUsd") is not None else _dec(ai.get("estimatedCost"))
        model = meta.get("servedModel") or meta.get("model") or ai.get("modelName") or ai.get("model") or "unknown"
        provider = meta.get("provider") or ai.get("modelProvider") or ai.get("provider") or "unknown"
        cur.execute("INSERT INTO model_event (tenant_id, event_id, request_uuid, provider, model_name, input_tokens, output_tokens, outcome, "
                    "stop_reason, cost_usd, prompt_hash, response_hash, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                    (tenant, eid, rid.bytes, str(provider)[:32], str(model)[:128], tin, tout, str(meta.get("status") or short(etype))[:64],
                     _cut(meta.get("stopReason"), 64), cost, _hex32(ai.get("promptHash")), _hex32(ai.get("responseHash")), SYSTEM, SYSTEM))
        out.update(model_calls=1, input_tokens=tin, output_tokens=tout)
        if etype == "ModelCallRefused" or env.get("outcome") == "DENIED":
            _policy(cur, tenant, eid, env, "llm-gateway:" + str(env.get("reasonCode") or "REFUSED"), str(model))
            out["denials"] = 1
    elif kind == "TOOL":
        inv = _uuid(meta.get("invocationId")) or _uuid(res.get("id")) or _uuid(env.get("eventId"))
        tool = ai.get("toolName") or (f"{meta.get('server')}.{meta.get('tool')}" if meta.get("tool") else env.get("action"))
        cur.execute("INSERT INTO tool_event (tenant_id, event_id, invocation_uuid, tool_name, effect, duration_ms, outcome, created_by, updated_by) "
                    "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                    (tenant, eid, inv.bytes, str(tool)[:160], _cut(meta.get("effect"), 32), _int(meta.get("durationMs")),
                     (short(etype) + (f" {env['reasonCode']}" if env.get("reasonCode") else ""))[:64], SYSTEM, SYSTEM))
        out["tool_calls"] = 1
        if etype == "ToolCallDenied" or env.get("outcome") == "DENIED":
            _policy(cur, tenant, eid, env, sec.get("authorizationPolicy") or "mcp-gateway:" + str(env.get("reasonCode") or "DENIED"), str(tool))
            out["denials"] = 1
    elif kind == "APPROVAL":
        approval = _uuid(ai.get("approvalId"))
        if approval:
            proposal = _uuid(meta.get("proposalId")) or (_uuid(res.get("id")) if src == "mcp-gateway" else None)
            outcome = short(etype) + (f" {env.get('reasonCode')}" if env.get("outcome") == "FAILURE" and env.get("reasonCode") else "")
            cur.execute("INSERT INTO approval_event (tenant_id, event_id, approval_uuid, proposal_uuid, command_type, summary, outcome, "
                        "created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                        (tenant, eid, approval.bytes, proposal.bytes if proposal else None, _cut(meta.get("commandType"), 100),
                         _cut(meta.get("summary"), 500), outcome[:64], SYSTEM, SYSTEM))
        if etype == "ProposalCreated":
            out["approvals"] = 1
    elif kind == "EFFECT":
        command = _uuid(meta.get("proposalId")) or _uuid(ai.get("approvalId")) or _uuid(res.get("id"))
        result = "EXECUTED" if etype == "ApprovalActionExecuted" else str(env.get("reasonCode") or "FAILED")
        cur.execute("INSERT INTO business_effect (tenant_id, event_id, command_uuid, approval_uuid, command_type, summary, target_service, "
                    "result_code, created_by, updated_by) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                    (tenant, eid, command.bytes, (_uuid(ai.get("approvalId")) or command).bytes, _cut(meta.get("commandType"), 100),
                     _cut(meta.get("summary"), 500), str(meta.get("targetService") or "unknown")[:100], result[:64], SYSTEM, SYSTEM))
        if etype == "ApprovalActionExecuted":
            out["effects"] = 1
    out["cost"] = cost  # type: ignore[assignment]
    return out


def _policy(cur, tenant: str, eid: int, env: dict, policy: str, subject: str) -> None:
    cur.execute("INSERT INTO policy_event (tenant_id, event_id, decision_uuid, policy_code, subject, outcome, reason_code, created_by, updated_by) "
                "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)",
                (tenant, eid, uuid.UUID(str(env["eventId"])).bytes, policy[:200], subject[:160], str(env.get("outcome") or "DENIED")[:64],
                 _cut(env.get("reasonCode"), 128), SYSTEM, SYSTEM))


def _totals(cur, tenant: str, trace: dict, env: dict, src: str, etype: str, kind: str, occurred: datetime, c: dict) -> None:
    ai, meta, actor = env.get("ai") or {}, env.get("metadata") or {}, env.get("actor") or {}
    agent_id, agent_code, title, status, ended, initiator = trace["agent_id"], trace["agent_code"], trace["task_title"], trace["run_status"], \
        trace["ended_at"], trace["initiator_hash"]
    if kind == "RUN":
        agent_id = _cut(ai.get("agentId"), 128) or agent_id
        agent_code = _cut(meta.get("agentCode"), 100) or agent_code
        title = _cut(meta.get("taskTitle"), 200) or title
        if occurred >= trace["last_event_at"] or status is None:
            status = _cut(meta.get("status"), 32) or status
        if etype in FINAL_RUN_EVENTS:
            ended = max(x for x in (ended, occurred) if x)
        if etype == "AgentRunQueued" and initiator is None and actor.get("type") == "USER" and actor.get("subject"):
            initiator = sha256(f"{actor.get('issuer') or ''}|{actor['subject']}".encode())
    elif agent_id is None and kind in ("MODEL", "TOOL", "APPROVAL", "EFFECT"):
        agent_id = _cut(ai.get("agentId") or ai.get("agentClientId") or meta.get("agentClientId"), 128)
    cur.execute("UPDATE execution_trace SET agent_id = %s, agent_code = %s, task_title = %s, run_status = %s, ended_at = %s, initiator_hash = %s, "
                "started_at = LEAST(started_at, %s), last_event_at = GREATEST(last_event_at, %s), event_count = event_count + 1, "
                "model_calls = model_calls + %s, tool_calls = tool_calls + %s, denials = denials + %s, approvals = approvals + %s, "
                "effects = effects + %s, input_tokens = input_tokens + %s, output_tokens = output_tokens + %s, cost_usd = cost_usd + %s, "
                "row_version = row_version + 1, updated_by = %s WHERE tenant_id = %s AND id = %s",
                (agent_id, agent_code, title, status, ended, initiator, occurred, occurred, c["model_calls"], c["tool_calls"], c["denials"],
                 c["approvals"], c["effects"], c["input_tokens"], c["output_tokens"], c.get("cost") or 0, SYSTEM, tenant, trace["id"]))


def _metric(cur, tenant: str, source_id: int, occurred: datetime, accepted: bool) -> None:
    bucket = occurred.replace(minute=0, second=0, microsecond=0)
    cur.execute("INSERT INTO audit_metric (tenant_id, source_id, bucket_start, event_count, rejected_count, created_by, updated_by) "
                "VALUES (%s,%s,%s,%s,%s,%s,%s) ON DUPLICATE KEY UPDATE event_count = event_count + VALUES(event_count), "
                "rejected_count = rejected_count + VALUES(rejected_count)",
                (tenant, source_id, bucket, 1 if accepted else 0, 0 if accepted else 1, SYSTEM, SYSTEM))
