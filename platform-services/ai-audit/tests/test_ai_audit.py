"""ai-audit's evidence, chain and checks, against a real MySQL schema.

Needs the local MySQL (SCM_LOCAL_DB_USER / SCM_LOCAL_DB_PASSWORD from infrastructure/.env). Uses its own database,
scm_ai_audit_pytest_db, created at the start and dropped at the end. Nothing is read from or sent to Kafka: the
envelopes below are built like the four AI services build theirs and handed to evidence.ingest directly; outbox rows
are checked in the database. The tamper tests at the end remove the append-only triggers of this test database only.
"""
from __future__ import annotations

import dataclasses
import json
import uuid
from datetime import datetime, timedelta, timezone

import pymysql
import pytest

from ai_audit.background import TENANT_WAIT, TenantNotYet, keep_evidence
from ai_audit.config import load_settings
from ai_audit.db import Database
from ai_audit.evidence import CHAIN_CODE, Rejected, ingest
from ai_audit.integrity import Anchorer, IntegrityError, anchor, verify
from ai_audit.migrations import migrate
from ai_audit.outbox import audit_envelope
from ai_audit.queries import NotFound, Queries

ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
TAMPER = "11111111-2222-4333-8444-555555555555"
TEST_DB = "scm_ai_audit_pytest_db"
ACTOR = {"type": "SYSTEM", "subject": "test", "clientId": None, "issuer": None}
T0 = datetime(2026, 12, 28, 9, 0, 0, tzinfo=timezone.utc)


def at(seconds: float) -> str:
    return (T0 + timedelta(seconds=seconds)).isoformat().replace("+00:00", "Z")


def envelope(service: str, etype: str, run: str | None, *, tenant: str = ACME, when: float = 0, outcome: str = "SUCCESS", ai: dict | None = None,
             metadata: dict | None = None, actor: dict | None = None, resource: dict | None = None, reason: str | None = None,
             security: dict | None = None, event_id: str | None = None) -> dict:
    """An audit envelope (contract v1) as the AI services publish it on scm.audit.events.v1."""
    block = {"agentId": "scm-agent-acme-buyer"}
    if run:
        block["executionId"] = run
    block.update(ai or {})
    e = {"eventId": event_id or str(uuid.uuid4()), "eventType": etype, "contractVersion": "1", "occurredAt": at(when), "tenantId": tenant,
         "source": {"service": service, "version": "1.0.0"}, "category": "AI", "action": etype, "outcome": outcome,
         "severity": "INFO" if outcome == "SUCCESS" else "WARNING", "reasonCode": reason,
         "actor": actor or {"type": "SERVICE", "clientId": "scm-agent-acme-buyer"}, "resource": resource or {"type": "AgentRun", "id": run},
         "correlationId": "corr-" + (run or "none")[:8], "metadata": metadata or {}, "ai": block}
    if security:
        e["security"] = security
    return e


def raw(e: dict) -> bytes:
    return json.dumps(e).encode()


def a_whole_run(tenant: str = ACME, title: str = "Reorder COLA-330-CAN at DC1") -> tuple[str, list[dict]]:
    """One AI run as the four services report it: queued by a person, two Claude calls (one older event with the run only in
    metadata), a tool call, a refused tool call, a proposal, its approval and the purchase order that was created."""
    run, approval, proposal = str(uuid.uuid4()), str(uuid.uuid4()), str(uuid.uuid4())
    req1, req2, inv1, inv2 = (str(uuid.uuid4()) for _ in range(4))
    rt = {"agentCode": "acme-buyer", "taskTitle": title}
    events = [
        envelope("agent-runtime", "AgentRunQueued", run, tenant=tenant, when=0, metadata={**rt, "status": "QUEUED"},
                 actor={"type": "USER", "subject": "u-123", "issuer": "http://kc/realms/rs", "clientId": "scm-agent-runtime-web"}),
        envelope("agent-runtime", "AgentRunStarted", run, tenant=tenant, when=1, metadata={**rt, "status": "RUNNING"}),
        envelope("llm-gateway", "ModelCallCompleted", None, tenant=tenant, when=4,
                 metadata={"agentRunId": run, "requestId": req1, "model": "claude-opus-5-5", "servedModel": "claude-opus-5-5", "provider": "SCRIPTED",
                           "inputTokens": 1200, "outputTokens": 300, "costUsd": "0.010800", "stopReason": "tool_use", "status": "COMPLETED",
                           "latencyMs": 2500},
                 ai={"promptHash": "ab" * 32, "responseHash": "cd" * 32}, resource={"type": "ModelRequest", "id": req1}),
        envelope("mcp-gateway", "ToolCallSucceeded", run, tenant=tenant, when=5,
                 metadata={"tool": "inventory.balance.get", "server": "scm-inventory", "effect": "READ", "durationMs": 180, "invocationId": inv1},
                 resource={"type": "ToolInvocation", "id": inv1}),
        envelope("mcp-gateway", "ToolCallDenied", run, tenant=tenant, when=6, outcome="DENIED", reason="TOOL_NOT_GRANTED",
                 metadata={"tool": "inventory.adjustment.create", "server": "scm-inventory", "effect": "WRITE", "durationMs": 3, "invocationId": inv2},
                 security={"authorizationPolicy": "mcp-gateway:grant"}, resource={"type": "ToolInvocation", "id": inv2}),
        envelope("llm-gateway", "ModelCallCompleted", run, tenant=tenant, when=9,
                 metadata={"requestId": req2, "model": "claude-opus-5-5", "provider": "SCRIPTED", "inputTokens": 1500, "outputTokens": 200,
                           "costUsd": "0.010000", "stopReason": "tool_use", "status": "COMPLETED", "latencyMs": 2000},
                 resource={"type": "ModelRequest", "id": req2}),
        envelope("mcp-gateway", "ProposalCreated", run, tenant=tenant, when=10, outcome="PENDING", ai={"approvalId": approval},
                 metadata={"commandType": "purchase-order.create", "summary": "PO for 120 COLA-330-CAN from SUP-1", "tool": "purchase-order.propose"},
                 resource={"type": "Proposal", "id": proposal}),
        envelope("approval-inbox", "ApprovalRequestCreated", run, tenant=tenant, when=11, outcome="PENDING", ai={"approvalId": approval},
                 metadata={"proposalId": proposal, "commandType": "purchase-order.create", "summary": "PO for 120 COLA-330-CAN from SUP-1"}),
        envelope("agent-runtime", "AgentRunWaiting", run, tenant=tenant, when=12, metadata={**rt, "status": "WAITING_APPROVAL"}),
        envelope("approval-inbox", "ApprovalRequestApproved", run, tenant=tenant, when=60, ai={"approvalId": approval},
                 metadata={"proposalId": proposal, "commandType": "purchase-order.create", "summary": "PO for 120 COLA-330-CAN from SUP-1"},
                 actor={"type": "USER", "subject": "u-456", "clientId": "scm-approval-inbox-web", "password": "never-kept"}),
        envelope("approval-inbox", "ApprovalActionExecuted", run, tenant=tenant, when=61, ai={"approvalId": approval},
                 metadata={"proposalId": proposal, "commandType": "purchase-order.create", "targetService": "purchase-order-service",
                           "summary": "PO for 120 COLA-330-CAN from SUP-1"}),
        envelope("agent-runtime", "AgentRunResumed", run, tenant=tenant, when=62, metadata={**rt, "status": "RUNNING"}),
        envelope("agent-runtime", "AgentRunCompleted", run, tenant=tenant, when=70, metadata={**rt, "status": "COMPLETED"}),
    ]
    return run, events


@pytest.fixture(scope="module")
def env():
    settings = dataclasses.replace(load_settings(), db_name=TEST_DB, dev_seed=True, tenant_sync_enabled=False, evidence_intake_enabled=False,
                                   outbox_relay_enabled=False, anchor_enabled=False)
    if not settings.db_password:
        pytest.skip("no local MySQL credentials")
    db = Database(settings)
    db.create_database_if_missing()
    with db.tx() as cur:
        cur.execute(f"DROP DATABASE IF EXISTS `{TEST_DB}`")
        cur.execute(f"CREATE DATABASE `{TEST_DB}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci")
    db.close()
    db = Database(settings)
    migrate(db, include_dev_seed=True)
    with db.tx() as cur:
        cur.execute("INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES (%s, 'TAMPER', 'ACTIVE', 1)", (TAMPER,))
    yield {"settings": settings, "db": db, "q": Queries(db, settings)}
    db.close()
    cleanup = Database(dataclasses.replace(settings, db_name="information_schema"))
    with cleanup.tx() as cur:
        cur.execute(f"DROP DATABASE IF EXISTS `{TEST_DB}`")
    cleanup.close()


def ingest_all(db, events) -> list[str]:
    return [ingest(db, raw(e)) for e in events]


def last_audit(env, tenant: str, etype: str) -> dict:
    """The audit envelope the relay will publish for the newest outbox row of this type."""
    row = env["db"].one("SELECT payload FROM outbox_event WHERE tenant_id = %s AND event_type = %s ORDER BY occurred_at DESC, aggregate_version DESC "
                        "LIMIT 1", (tenant, etype))
    return audit_envelope(json.loads(row["payload"]), env["settings"])


def head(db, tenant: str) -> dict:
    return db.one("SELECT head_sequence, head_hash FROM audit_chain WHERE tenant_id = %s AND chain_code = %s", (tenant, CHAIN_CODE))


# ------------------------------------------------------------------------------------------------------------ intake

def test_a_whole_run_becomes_one_trace(env):
    run, events = a_whole_run()
    before = (head(env["db"], ACME) or {"head_sequence": 0})["head_sequence"]
    out = ingest_all(env["db"], events)
    assert all("-> run " + run[:8] in o for o in out), out
    assert head(env["db"], ACME)["head_sequence"] == before + len(events)
    t = env["q"].trace(ACME, run)
    assert t["status"] == "COMPLETED" and t["final"] and t["taskTitle"] == "Reorder COLA-330-CAN at DC1"
    assert t["agent"] == {"id": "scm-agent-acme-buyer", "code": "acme-buyer"}
    assert t["counts"] == {"events": 13, "modelCalls": 2, "toolCalls": 2, "denials": 1, "proposals": 1, "effects": 1}
    assert t["tokens"] == {"input": 2700, "output": 500} and t["costUsd"] == "0.020800"
    assert t["durationMs"] == 70_000 and t["startedByPerson"] and len(t["initiatorHash"]) == 64
    assert t["services"] == ["agent-runtime", "approval-inbox", "llm-gateway", "mcp-gateway"]
    spans = {s["key"].split(":")[0]: s for s in t["spans"]}
    assert spans["run"]["status"] == "COMPLETED" and not spans["run"]["open"] and spans["run"]["barOffset"] == 0
    first_model = [s for s in t["spans"] if s["key"].startswith("model:")][0]
    assert first_model["durationMs"] == 2500 and first_model["parentKey"] == "run" and "1200 in / 300 out" in first_model["detail"]
    assert all(0 <= s["barOffset"] < 200 and 1 <= s["barWidth"] <= 200 - s["barOffset"] for s in t["spans"])
    approval = [s for s in t["spans"] if s["key"].startswith("approval:")]
    assert len(approval) == 1 and approval[0]["status"] == "EXECUTED" and approval[0]["service"] == "mcp-gateway"
    assert approval[0]["durationMs"] == 51_000 and not approval[0]["open"]
    assert [m["promptHash"] for m in t["modelCalls"]] == ["ab" * 32, None]
    assert {x["tool"]: x["outcome"] for x in t["toolCalls"]} == {"scm-inventory.inventory.balance.get": "SUCCEEDED",
                                                                 "scm-inventory.inventory.adjustment.create": "DENIED TOOL_NOT_GRANTED"}
    assert t["policyDecisions"][0]["policy"] == "mcp-gateway:grant" and t["policyDecisions"][0]["reasonCode"] == "TOOL_NOT_GRANTED"
    assert [a["outcome"] for a in t["approvals"]] == ["PROPOSED", "CREATED", "APPROVED"]
    assert t["approvals"][1]["link"].endswith("/ui/requests/" + t["approvals"][1]["approvalId"]) and t["approvals"][0]["link"] is None
    assert t["effects"][0]["result"] == "EXECUTED" and t["effects"][0]["targetService"] == "purchase-order-service"
    assert t["links"]["run"].endswith("/ui/runs/" + run)
    assert [e["sequence"] for e in t["events"]] == sorted(e["sequence"] for e in t["events"])


def test_the_evidence_is_kept_as_received_with_secrets_masked(env):
    run, events = a_whole_run()
    ingest_all(env["db"], events)
    approved = [e for e in events if e["eventType"] == "ApprovalRequestApproved"][0]
    e = env["q"].event(ACME, approved["eventId"])
    assert e["contentIntact"] and e["recomputedHash"] == e["contentHash"]
    assert e["evidence"]["actor"]["password"] == "***" and e["evidence"]["metadata"] == approved["metadata"]
    assert e["chain"]["sequence"] and len(e["chain"]["entryHash"]) == 64 and e["runId"] == run


def test_what_is_not_ai_evidence_is_passed_over(env):
    run = str(uuid.uuid4())
    assert ingest(env["db"], b"not json") == "ignored: not JSON"
    assert ingest(env["db"], b"[1]") == "ignored: not an object"
    assert ingest(env["db"], raw(envelope("purchase-order-service", "PurchaseOrderCreated", run))) == "ignored: not an AI service"
    no_ai = envelope("agent-runtime", "AgentRunQueued", run)
    del no_ai["ai"]
    assert ingest(env["db"], raw(no_ai)) == "ignored: no ai block"
    assert ingest(env["db"], raw(envelope("llm-gateway", "ModelCallCompleted", None))) == "ignored: names no run"
    with pytest.raises(NotFound):
        env["q"].trace(ACME, run)


def test_a_repeated_message_is_kept_once(env):
    run, events = a_whole_run()
    ingest_all(env["db"], events[:3])
    h = head(env["db"], ACME)
    assert ingest(env["db"], raw(events[1])) == "duplicate"
    assert head(env["db"], ACME) == h
    assert env["q"].trace(ACME, run)["counts"]["events"] == 3


def test_events_out_of_order_still_give_the_right_run(env):
    run, events = a_whole_run()
    done = [e for e in events if e["eventType"] == "AgentRunCompleted"][0]
    ingest(env["db"], raw(done))
    ingest_all(env["db"], [e for e in events if e is not done])
    t = env["q"].trace(ACME, run)
    assert t["status"] == "COMPLETED" and t["durationMs"] == 70_000 and t["counts"]["events"] == 13
    assert t["startedAt"].startswith("2026-12-28T09:00:00")


def test_evidence_of_an_unknown_tenant_waits_then_is_passed_over(env):
    unknown = str(uuid.uuid4())
    e = raw(envelope("agent-runtime", "AgentRunQueued", str(uuid.uuid4()), tenant=unknown))
    with pytest.raises(Rejected):
        ingest(env["db"], e)
    waiting: dict = {}
    with pytest.raises(TenantNotYet):
        keep_evidence(env["db"], e, waiting, now=1000.0)
    with pytest.raises(TenantNotYet):
        keep_evidence(env["db"], e, waiting, now=1000.0 + TENANT_WAIT - 1)
    assert keep_evidence(env["db"], e, waiting, now=1000.0 + TENANT_WAIT).startswith("rejected: tenant")
    assert waiting == {}
    assert head(env["db"], unknown) is None


def test_each_tenant_has_its_own_chain_and_sees_only_its_runs(env):
    g_run, g_events = a_whole_run(GLOBEX, "Globex reorder")
    ingest_all(env["db"], g_events)
    assert head(env["db"], GLOBEX)["head_sequence"] == 13
    with pytest.raises(NotFound):
        env["q"].trace(ACME, g_run)
    with pytest.raises(NotFound):
        env["q"].event(ACME, g_events[0]["eventId"])
    assert env["q"].trace(GLOBEX, g_run)["taskTitle"] == "Globex reorder"
    assert all(r["runId"] != g_run for r in env["q"].traces(ACME, size=200)["content"])


def test_lists_filter_and_page(env):
    q = env["q"]
    denied = q.traces(ACME, denied=True, size=200)
    assert denied["totalElements"] >= 1 and all(r["counts"]["denials"] > 0 for r in denied["content"])
    assert all(r["status"] == "COMPLETED" for r in q.traces(ACME, status="COMPLETED", size=200)["content"])
    assert q.traces(ACME, q="COLA-330", size=1)["totalPages"] >= 2
    assert q.traces(ACME, q="no such task")["totalElements"] == 0
    tools = q.events(ACME, source="mcp-gateway", size=200)["content"]
    assert tools and all(e["service"] == "mcp-gateway" for e in tools)
    assert all(e["outcome"] == "DENIED" for e in q.events(ACME, outcome="DENIED")["content"])
    assert "ToolCallDenied" in q.event_types(ACME) and "scm-agent-acme-buyer" in q.agents(ACME)
    o = q.overview(ACME)
    assert o["totals"]["denials"] >= 1 and o["denials"][0]["policy"] == "mcp-gateway:grant"
    assert {s["service"] for s in o["sources"]} == {"agent-runtime", "llm-gateway", "mcp-gateway", "approval-inbox"}


# ------------------------------------------------------------------------------------------------------------ chain

def test_verify_passes_and_is_recorded(env):
    out = verify(env["db"], env["settings"], ACME, "acme.auditor", ACTOR, "corr-1")
    h = head(env["db"], ACME)
    assert out["result"] == "PASSED" and out["issues"] == 0 and out["entriesChecked"] == h["head_sequence"] == out["headSequence"]
    x = env["q"].check(ACME, out["checkId"])
    assert x["result"] == "PASSED" and x["issueList"] == [] and x["by"] == "acme.auditor" and x["kind"] == "MANUAL"
    audit = last_audit(env, ACME, "AiEvidenceChainVerified")
    assert audit["source"]["service"] == "ai-audit" and audit["category"] == "SYSTEM" and audit["metadata"]["result"] == "PASSED" and audit["metadata"]["headHash"] == h["head_hash"].hex()
    with pytest.raises(IntegrityError) as e:
        verify(env["db"], env["settings"], TAMPER, "x", ACTOR, "c")
    assert e.value.code == "NO_EVIDENCE_YET"


def test_events_that_arrive_during_a_check_are_no_tampering(env, monkeypatch):
    from ai_audit import integrity
    waiting, real = a_whole_run()[1], integrity.content_hash

    def and_meanwhile(evidence):
        while waiting:
            ingest_all(env["db"], [waiting.pop(0)])
        return real(evidence)
    monkeypatch.setattr(integrity, "BATCH", 1)
    monkeypatch.setattr(integrity, "content_hash", and_meanwhile)
    before = head(env["db"], ACME)["head_sequence"]
    out = verify(env["db"], env["settings"], ACME, "acme.auditor", ACTOR, "corr-5")
    assert out["result"] == "PASSED" and out["headSequence"] == before < head(env["db"], ACME)["head_sequence"]
    monkeypatch.undo()
    assert verify(env["db"], env["settings"], ACME, "acme.auditor", ACTOR, "corr-6")["result"] == "PASSED"


def test_anchor_signs_the_head_once_per_new_head(env):
    out = anchor(env["db"], env["settings"], ACME, "acme.auditor", ACTOR, "corr-2")
    h = head(env["db"], ACME)
    assert out["sequence"] == h["head_sequence"] and out["anchorHash"] == h["head_hash"].hex() and out["signature"].startswith("hmac-sha256:")
    with pytest.raises(IntegrityError) as e:
        anchor(env["db"], env["settings"], ACME, "acme.auditor", ACTOR, "corr-3")
    assert e.value.code == "NOTHING_NEW" and e.value.status == 409
    ob = last_audit(env, ACME, "AiEvidenceChainAnchored")
    assert ob["metadata"]["anchorHash"] == out["anchorHash"] and ob["metadata"]["signature"] == out["signature"]
    c = env["q"].chain(ACME)
    assert c["lastAnchor"]["sequence"] == out["sequence"] and c["sinceLastAnchor"] == 0
    ingest_all(env["db"], a_whole_run()[1][:2])
    assert env["q"].chain(ACME)["sinceLastAnchor"] == 2
    assert verify(env["db"], env["settings"], ACME, "acme.auditor", ACTOR, "corr-4")["result"] == "PASSED"


def test_the_daily_anchorer_anchors_and_verifies_once_a_day(env):
    s = dataclasses.replace(env["settings"], anchor_hour_utc=6)
    a = Anchorer(s, env["db"])
    today = datetime.now(timezone.utc).replace(hour=5, minute=0, second=0, microsecond=0)
    assert a.run_once(today) == 0
    n = a.run_once(today.replace(hour=7))
    assert n >= 2  # ACME has new entries since the manual anchor, GLOBEX was never anchored
    rows = env["db"].all("SELECT tenant_id FROM chain_anchor WHERE created_by = 'ai-audit/anchorer'")
    assert {r["tenant_id"] for r in rows} >= {ACME, GLOBEX}
    assert env["q"].chain(GLOBEX)["lastCheck"]["kind"] == "SCHEDULED"
    ingest_all(env["db"], a_whole_run(GLOBEX)[1][:1])
    assert a.run_once(today.replace(hour=8)) == 0  # already anchored today


def test_evidence_cannot_be_changed_or_deleted(env):
    db = env["db"]
    for table, change in (("audit_event", "evidence = JSON_OBJECT('x', 1)"), ("chain_entry", "entry_hash = REPEAT(0x00, 32)"),
                          ("model_event", "input_tokens = 0"), ("tool_event", "outcome = 'SUCCEEDED'"), ("policy_event", "outcome = 'ALLOW'"),
                          ("approval_event", "outcome = 'APPROVED'"), ("business_effect", "result_code = 'EXECUTED'"),
                          ("chain_anchor", "anchor_hash = REPEAT(0x00, 32)"), ("integrity_check", "result = 'PASSED'")):
        row = db.one(f"SELECT id FROM {table} WHERE tenant_id = %s LIMIT 1", (ACME,))
        assert row, table
        for sql in (f"UPDATE {table} SET {change} WHERE tenant_id = %s AND id = %s", f"DELETE FROM {table} WHERE tenant_id = %s AND id = %s"):
            with pytest.raises(pymysql.err.OperationalError, match="append-only"):
                with db.tx() as cur:
                    cur.execute(sql, (ACME, row["id"]))


# ------------------------------------------------------------------------------------------------------------ tamper (last: drops triggers)

def _drop(db, *triggers: str) -> None:
    with db.tx() as cur:
        for t in triggers:
            cur.execute(f"DROP TRIGGER IF EXISTS {t}")


def test_verify_finds_changed_evidence(env):
    db = env["db"]
    run, events = a_whole_run(TAMPER, "Tamper target")
    ingest_all(db, events)
    assert verify(db, env["settings"], TAMPER, "t", ACTOR, "c")["result"] == "PASSED"
    anchor(db, env["settings"], TAMPER, "t", ACTOR, "c")
    _drop(db, "audit_event_no_update")
    target = events[4]["eventId"]  # the refused tool call: someone hides the refusal
    with db.tx() as cur:
        cur.execute("UPDATE audit_event SET evidence = JSON_SET(evidence, '$.outcome', 'SUCCESS'), outcome = 'SUCCESS' "
                    "WHERE tenant_id = %s AND event_uuid = %s", (TAMPER, uuid.UUID(target).bytes))
    out = verify(db, env["settings"], TAMPER, "t", ACTOR, "c")
    assert out["result"] == "FAILED"
    issues = env["q"].check(TAMPER, out["checkId"])["issueList"]
    assert [(i["code"], i["sequence"]) for i in issues] == [("CONTENT_CHANGED", 5)] and target in issues[0]["detail"]
    assert env["q"].event(TAMPER, target)["contentIntact"] is False
    ob = last_audit(env, TAMPER, "AiEvidenceChainVerified")
    assert ob["outcome"] == "FAILURE" and ob["severity"] == "CRITICAL" and ob["metadata"]["issueCodes"] == ["CONTENT_CHANGED"]


def test_verify_finds_a_rewritten_hash_a_removed_entry_and_a_moved_anchor(env):
    db = env["db"]
    _drop(db, "chain_entry_no_update", "chain_entry_no_delete", "chain_anchor_no_update")
    with db.tx() as cur:
        # covering up the change above: the content hash is recomputed ... but then the entry no longer matches
        cur.execute("SELECT e.id, e.evidence FROM audit_event e JOIN chain_entry c ON c.tenant_id = e.tenant_id AND c.event_id = e.id "
                    "WHERE e.tenant_id = %s AND c.sequence_no = 5", (TAMPER,))
        r = cur.fetchone()
        from ai_audit.evidence import content_hash
        cur.execute("UPDATE audit_event SET content_hash = %s WHERE tenant_id = %s AND id = %s", (content_hash(r["evidence"]), TAMPER, r["id"]))
        cur.execute("DELETE FROM chain_entry WHERE tenant_id = %s AND sequence_no = 9", (TAMPER,))
        cur.execute("UPDATE chain_anchor SET anchor_hash = REPEAT(0x01, 32) WHERE tenant_id = %s", (TAMPER,))
    out = verify(db, env["settings"], TAMPER, "t", ACTOR, "c")
    codes = {(i["code"], i["sequence"]) for i in env["q"].check(TAMPER, out["checkId"])["issueList"]}
    assert ("ENTRY_CHANGED", 5) in codes and ("GAP", 10) in codes and ("BROKEN_LINK", 10) in codes
    assert ("UNCHAINED_EVENT", 0) in codes and ("ANCHOR_MISMATCH", 13) in codes and ("ANCHOR_SIGNATURE", 13) in codes
    assert out["result"] == "FAILED"
    # the other tenants' chains are untouched
    assert verify(db, env["settings"], ACME, "t", ACTOR, "c")["result"] == "PASSED"
