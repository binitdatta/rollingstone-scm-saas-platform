"""Cancelled agent runs, applied to the gateway's proposals.

agent-runtime publishes the end of every run on scm.agent-runtime.events.v1. When a run is cancelled, nobody waits for its
proposals any more: those still PENDING_APPROVAL are withdrawn here, and the approval inbox then cancels the request
(ProposalWithdrawn). A proposal a person already decided stays as decided. Runs that ended in another way keep their
proposals: a person may still find them useful.

Applying an event twice changes nothing: the second time there is no pending proposal left.
"""
from __future__ import annotations

import json
import uuid

from .db import Database
from .gateway import ProposalStateError, withdraw_run_proposal

CONSUMER = "mcp-gateway-run-sync"


def apply_run_event(db: Database, raw: bytes | str) -> str:
    """One message of scm.agent-runtime.events.v1. Returns what happened (for logs and tests)."""
    try:
        e = json.loads(raw)
    except (ValueError, TypeError):
        return "ignored: not JSON"
    if not isinstance(e, dict) or e.get("eventType") != "AgentRunCancelled":
        return "ignored: " + str(e.get("eventType") if isinstance(e, dict) else "not an event")
    p = e.get("payload") or {}
    tenant_id = e.get("tenantId")
    try:
        run = uuid.UUID(str(p.get("runId")))
    except ValueError:
        return "ignored: no run id"
    rows = db.all("SELECT c.command_uuid FROM business_command c JOIN tool_request r ON r.tenant_id = c.tenant_id AND r.id = c.request_id "
                  "WHERE c.tenant_id = %s AND r.agent_run_uuid = %s AND r.agent_client_id = %s AND c.status = 'PENDING_APPROVAL'",
                  (tenant_id, run.bytes, str(p.get("agentClientId"))))
    if not rows:
        return "ignored: no pending proposal of this run"
    n = 0
    for r in rows:
        try:
            withdraw_run_proposal(db, tenant_id, str(uuid.UUID(bytes=bytes(r["command_uuid"]))))
            n += 1
        except ProposalStateError:      # decided or expired in the meantime
            pass
    return f"run {run} cancelled: {n} proposal(s) withdrawn"
