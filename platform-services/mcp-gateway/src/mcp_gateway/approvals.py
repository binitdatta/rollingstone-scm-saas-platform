"""Decisions of the approval inbox, applied to the gateway's proposals.

approval-inbox publishes its requests' outcomes on scm.approval-inbox.events.v1. The gateway follows them so that a
proposal's status (and the agent that made it) shows what became of it:

    ApprovalRequestApproved    PENDING_APPROVAL -> APPROVED
    ApprovalRequestRejected    PENDING_APPROVAL -> REJECTED
    ApprovalActionExecuted     APPROVED / FAILED -> EXECUTED   (decision_note: what the domain service created)
    ApprovalActionFailed       APPROVED / FAILED -> FAILED     (the approver may retry in the inbox)

Each event is applied once (inbox_event). An outcome that no longer fits - the proposal was withdrawn or expired here
before the inbox's decision arrived - is recorded in business_audit and otherwise ignored. The inbox itself publishes the
audit trail of its decisions; the gateway adds none.
"""
from __future__ import annotations

import json
import logging
import uuid

from .db import Database
from .outbox import now_utc

log = logging.getLogger(__name__)
CONSUMER = "mcp-gateway-approval-sync"
TRANSITIONS = {
    "ApprovalRequestApproved": ({"PENDING_APPROVAL"}, "APPROVED"),
    "ApprovalRequestRejected": ({"PENDING_APPROVAL"}, "REJECTED"),
    "ApprovalActionExecuted": ({"PENDING_APPROVAL", "APPROVED", "FAILED"}, "EXECUTED"),
    "ApprovalActionFailed": ({"APPROVED", "FAILED"}, "FAILED"),
}


def apply_inbox_event(db: Database, raw: bytes | str) -> str:
    """One message of scm.approval-inbox.events.v1. Returns what happened (for logs and tests)."""
    try:
        e = json.loads(raw)
    except (ValueError, TypeError):
        return "ignored: not JSON"
    etype = e.get("eventType")
    if etype not in TRANSITIONS:
        return "ignored: " + str(etype)
    p = e.get("payload") or {}
    tenant_id = e.get("tenantId")
    try:
        event_id = uuid.UUID(str(e.get("eventId")))
        proposal = uuid.UUID(str(p.get("proposalId")))
    except ValueError:
        return "ignored: no event or proposal id"
    allowed, after = TRANSITIONS[etype]
    by = str(p.get("decidedBy") or p.get("executedBy") or "approval-inbox")[:255]
    note = p.get("note") or p.get("resultRef") or p.get("error")
    with db.tx() as cur:
        cur.execute("SELECT 1 FROM tenant_registry WHERE tenant_id = %s", (tenant_id,))
        if cur.fetchone() is None:
            return "ignored: unknown tenant"
        cur.execute("SELECT 1 FROM inbox_event WHERE tenant_id = %s AND consumer_name = %s AND event_id = %s",
                    (tenant_id, CONSUMER, event_id.bytes))
        if cur.fetchone():
            return "duplicate"
        cur.execute("INSERT INTO inbox_event (tenant_id, consumer_name, event_id) VALUES (%s,%s,%s)", (tenant_id, CONSUMER, event_id.bytes))
        cur.execute("SELECT id, status FROM business_command WHERE tenant_id = %s AND command_uuid = %s FOR UPDATE",
                    (tenant_id, proposal.bytes))
        cmd = cur.fetchone()
        if cmd is None:
            return "ignored: unknown proposal"
        before = cmd["status"]
        if before == after:
            return f"{proposal}: already {after}"
        changed = {"status": [before, after], "inboxEvent": etype, "note": note}
        if before not in allowed:
            cur.execute("INSERT INTO business_audit (tenant_id, entity_type, entity_id, operation, actor_subject, correlation_id, changed_fields) "
                        "VALUES (%s,'BusinessCommand',%s,'UPDATE',%s,%s,%s)",
                        (tenant_id, cmd["id"], by, str(proposal), json.dumps(dict(changed, applied=False))))
            log.warning("Inbox outcome %s for proposal %s ignored: the proposal is %s here", etype, proposal, before)
            return f"{proposal}: {etype} ignored, proposal is {before}"
        decided = after in ("APPROVED", "REJECTED") or before == "PENDING_APPROVAL"
        cur.execute("UPDATE business_command SET status = %s, decided_at = COALESCE(CASE WHEN %s THEN %s END, decided_at), "
                    "decided_by = COALESCE(CASE WHEN %s THEN %s END, decided_by), decision_note = %s, updated_by = 'approval-inbox', "
                    "row_version = row_version + 1 WHERE tenant_id = %s AND id = %s",
                    (after, decided, now_utc(), decided, by, (str(note)[:500] if note else None), tenant_id, cmd["id"]))
        cur.execute("INSERT INTO business_audit (tenant_id, entity_type, entity_id, operation, actor_subject, correlation_id, changed_fields) "
                    "VALUES (%s,'BusinessCommand',%s,%s,%s,%s,%s)",
                    (tenant_id, cmd["id"], "REJECT" if after == "REJECTED" else ("APPROVE" if after == "APPROVED" else "UPDATE"), by,
                     str(proposal), json.dumps(changed)))
    return f"{proposal}: {before} -> {after}"
