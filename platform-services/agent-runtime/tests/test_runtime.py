"""The whole agent runtime in-process: people give AI employees tasks through the REST API and the UI; the LangGraph loop
thinks, calls tools, waits for approvals and colleagues, and finishes.

Needs the local MySQL (SCM_LOCAL_DB_USER / SCM_LOCAL_DB_PASSWORD from infrastructure/.env). Uses its own two databases,
created at the start and dropped at the end. Stand-ins replace what lies outside: Claude (a scripted brain that follows
"do:<tool> <json>" lines in the task), mcp-gateway (scripted tools), Keycloak (token "tok:<name>" is the caller of that
name below) and the approval inbox (its Kafka events are handed to the consumer function directly). Nothing goes to
Kafka, nothing costs anything. Workers are not started: each test drives them with drain().
"""
from __future__ import annotations

import dataclasses
import json
import re
import secrets
import time
import uuid
from datetime import timedelta

import pytest
from starlette.testclient import TestClient

from agent_runtime import ui
from agent_runtime.background import DECISIONS, GATEWAY, INBOX, PROPOSALS, apply_decision_event, apply_platform_event
from agent_runtime.brain import Reply
from agent_runtime.config import load_settings
from agent_runtime.db import Database
from agent_runtime.main import build_app
from agent_runtime.outbox import now_utc
from agent_runtime.security import Actor, AuthError
from agent_runtime.tools import ToolOutcome

ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
REG_DB, ORCH_DB = "scm_ai_agent_registry_pytest_db", "scm_ai_orchestration_pytest_db"
CALLERS = {
    "acme.operator": {"roles": ["ai-agent-operator"], "tenant_id": ACME},
    "acme.governor": {"roles": ["ai-governance-admin"], "tenant_id": ACME},
    "acme.buyer": {"roles": ["procurement-buyer"], "tenant_id": ACME},
    "acme.viewer": {"roles": ["tenant-viewer"], "tenant_id": ACME},
    "acme.nobody": {"roles": ["offline_access"], "tenant_id": ACME},
    "acme.agent": {"azp": "scm-agent-acme-buyer", "roles": ["ai-agent", "tenant-viewer"], "tenant_id": ACME},
    "acme.workers": {"azp": "scm-ai-workers-acme", "roles": ["ai-work-dispatcher", "tenant-viewer"], "tenant_id": ACME},
    "globex.operator": {"roles": ["ai-agent-operator"], "tenant_id": GLOBEX},
    "platform.support": {"roles": ["platform-support"]},
    "platform.admin": {"roles": ["platform-admin"]},
}


def claims_of(name: str) -> dict:
    c = CALLERS[name]
    out = {"sub": str(uuid.uuid5(uuid.NAMESPACE_DNS, name)), "preferred_username": name if "azp" not in c else "service-account-" + c["azp"],
           "name": name.title(), "iss": "test", "azp": c.get("azp", "scm-agent-runtime-web"), "exp": int(time.time()) + 3600, "roles": c["roles"]}
    if c.get("tenant_id"):
        out["tenant_id"] = c["tenant_id"]
    return out


class FakeVerifier:
    def decode(self, token: str, audience):
        if not token.startswith("tok:") or token[4:] not in CALLERS:
            raise AuthError(401, "INVALID_TOKEN", "The bearer token is not valid: DecodeError")
        return claims_of(token[4:])

    def actor(self, token: str) -> Actor:
        return Actor.from_claims(self.decode(token, None))


class FakeTokens:
    """Keycloak's client-credentials grant for the employees."""

    def __init__(self):
        self.issued: list[str] = []

    def token(self, ident) -> str:
        self.issued.append(ident.client_id)
        return "agent:" + ident.client_id

    def forget(self, client_id=None):
        pass

    def check(self, ident) -> dict:
        return {"status": "HEALTHY", "problems": [], "claims": {"azp": ident.client_id}}


class FakeTools:
    """mcp-gateway: every tool of the catalog, answering with canned facts; propose_* return a receipt."""

    def __init__(self):
        self.calls: list[tuple[str, str, dict, str]] = []
        self.receipts: list[dict] = []

    def definitions(self, servers, caller, cache_key):
        from agent_runtime.catalog import TOOL_SERVER
        return {n: {"name": n, "description": f"{n} (stand-in)", "input_schema": {"type": "object", "properties": {}}, "server": s}
                for n, s in TOOL_SERVER.items() if s in servers}

    def call(self, server, name, args, caller) -> ToolOutcome:
        self.calls.append((server, name, args, caller.token))
        if args.get("fail"):
            return ToolOutcome(True, "DENIED [NO_GRANT]: not granted", None, 3, "NO_GRANT")
        if name.startswith("propose_"):
            r = {"proposalId": str(uuid.uuid4()), "status": "PENDING_APPROVAL", "commandType": "CreatePurchaseOrder", "targetService": "purchase-order-service",
                 "summary": f"{name} {json.dumps(args)}"[:120], "approvalId": str(uuid.uuid4()), "actionHash": secrets.token_hex(32),
                 "expiresAt": (now_utc() + timedelta(hours=24)).isoformat() + "Z", "note": "Nothing changes until a person approves it."}
            self.receipts.append(r)
            return ToolOutcome(False, json.dumps(r), r, 5)
        facts = {"tool": name, "args": args, "available": 42}
        return ToolOutcome(False, json.dumps(facts), facts, 4)


class FakeBrain:
    """Claude: on the first turn calls every tool named by a "do:<tool> <json>" line of the task (all in one turn); after
    tool results, answers with a text that quotes them. "fail:<CODE>" makes the call fail like llm-gateway would."""

    def __init__(self):
        self.turns: list = []

    def think(self, turn) -> Reply:
        self.turns.append(turn)
        first = turn.messages[0]["content"]
        if m := re.search(r"fail:(\w+)", first):
            return Reply(ok=False, http_status=402, error_code=m.group(1), error_message="Budget used up", latency_ms=1)
        last = turn.messages[-1]
        usage = dict(model="claude-opus-5-5", input_tokens=1000, output_tokens=100, llm_request_id=str(uuid.uuid4()), http_status=200, latency_ms=7,
                     routed_model="claude-opus-5-5")
        thinking = {"type": "thinking", "thinking": "I should look this up.", "signature": "sig"}
        if len(turn.messages) == 1:
            uses = [{"type": "tool_use", "id": f"toolu_{i}_{secrets.token_hex(4)}", "name": name, "input": json.loads(args or "{}")}
                    for i, (name, args) in enumerate(re.findall(r"do:(\w+) ?(\{.*?\})?\s*$", first, re.M))]
            if uses:
                return Reply(ok=True, content=[thinking, {"type": "text", "text": "Let me check."}, *uses], stop_reason="tool_use", **usage)
        results = last["content"] if last["role"] == "user" and isinstance(last["content"], list) else []
        text = "Final report. " + " | ".join(str(r.get("content"))[:1500] for r in results)
        return Reply(ok=True, content=[thinking, {"type": "text", "text": text}], stop_reason="end_turn", **usage)


def _drop(settings):
    db = Database(settings, "information_schema", settings.registry_db_user, settings.registry_db_password, size=1)
    with db.tx() as cur:
        for name in (REG_DB, ORCH_DB):
            cur.execute(f"DROP DATABASE IF EXISTS `{name}`")
    db.close()


@pytest.fixture(scope="module")
def rt():
    settings = dataclasses.replace(load_settings(), registry_db=REG_DB, orchestration_db=ORCH_DB, tenant_sync_enabled=False, outbox_relay_enabled=False,
                                   approval_sync_enabled=False, dev_seed=True,
                                   llm_gateway_url="http://127.0.0.1:9", mcp_gateway_url="http://127.0.0.1:9")
    if not settings.registry_db_password:
        pytest.skip("no local MySQL credentials")
    _drop(settings)
    brain, tools, tokens = FakeBrain(), FakeTools(), FakeTokens()
    app, ctx = build_app(settings, start_workers=False, tools=tools, brain=brain, tokens=tokens, verifier=FakeVerifier())
    with TestClient(app) as client:
        yield {"client": client, "ctx": ctx, "brain": brain, "tools": tools, "tokens": tokens}
    _drop(settings)


# ------------------------------------------------------------------------------------------------- helpers
def api(rt, method: str, path: str, who: str | None, body=None, headers=None):
    h = dict(headers or {})
    if who:
        h["Authorization"] = "Bearer tok:" + who
    return rt["client"].request(method, path, json=body, headers=h)


def drain(rt, limit: int = 50) -> int:
    n = 0
    while n < limit and rt["ctx"].runtime.work_once("test-worker"):
        n += 1
    return n


def give(rt, agent: str, task: str, who: str = "acme.operator") -> str:
    r = api(rt, "POST", f"/api/v1/agents/{agent}/runs", who, {"task": task})
    assert r.status_code == 202, r.text
    return r.json()["runId"]


def run(rt, run_id: str, who: str = "acme.viewer") -> dict:
    r = api(rt, "GET", f"/api/v1/runs/{run_id}", who)
    assert r.status_code == 200, r.text
    return r.json()


def kinds(r: dict) -> list[str]:
    return [e["kind"] for e in r["events"]]


def orch(rt, sql: str, args=()):
    return rt["ctx"].orch_db.all(sql, args)


def inbox_event(rt, event_type: str, proposal_id: str, **payload) -> str:
    e = {"eventId": str(uuid.uuid4()), "eventType": event_type, "tenantId": ACME, "aggregateType": "ApprovalRequest",
         "payload": {"proposalId": proposal_id, "key": proposal_id, **payload}}
    return apply_decision_event(rt["ctx"].runtime, json.dumps(e), INBOX, DECISIONS)


def signed_in(rt, who: str) -> str:
    sid, csrf = secrets.token_urlsafe(16), secrets.token_urlsafe(16)
    ui.SESSIONS[sid] = {"seen": time.time(), "csrf": csrf, "tenant": None, "flash": None, "claims": claims_of(who), "exp": int(time.time()) + 3600,
                        "access_token": "tok:" + who}
    flask_app = rt["ctx"].flask_app
    with flask_app.test_client() as c:
        with c.session_transaction() as s:
            s["sid"] = sid
        cookie = c.get_cookie("AGENTRT_SESSION").value
    rt["client"].cookies.set("AGENTRT_SESSION", cookie)
    return csrf


AVAIL = 'do:get_item_availability {"itemCode": "SKU-1001", "facilityCode": "DC-CHI"}'
PROPOSE = 'do:propose_purchase_order {"supplierCode": "SUP-01", "facilityCode": "DC-CHI", "lines": [{"itemCode": "SKU-1001", "quantity": 100}]}'


# ------------------------------------------------------------------------------------------------- start-up
def test_health_and_the_employees_are_provisioned(rt):
    h = rt["client"].get("/actuator/health").json()
    assert h["status"] == "UP", h
    from agent_runtime.background import check_identities
    assert set(check_identities(rt["ctx"].registry, rt["ctx"].tokens).values()) == {"HEALTHY"}
    agents = api(rt, "GET", "/api/v1/agents", "acme.viewer").json()
    assert [a["code"] for a in agents] == ["buyer", "order-desk", "inventory-controller", "wave-planner"]
    buyer = agents[0]
    assert buyer["name"] == "Riley" and buyer["clientId"] == "scm-agent-acme-buyer" and buyer["status"] == "ACTIVE" and buyer["version"] == 1
    assert {"propose_purchase_order", "get_item_availability"} <= {t["name"] for t in buyer["tools"]}
    assert buyer["colleagues"] == ["inventory-controller"] and buyer["health"] == "HEALTHY"
    g = api(rt, "GET", "/api/v1/agents", "globex.operator").json()
    assert [a["clientId"] for a in g] == ["scm-agent-globex-buyer"] and g[0]["colleagues"] == []
    assert "ask" not in g[0]["instructions"].lower().split("ask_colleague")[0][-5:]  # GLOBEX's buyer has no colleague text
    nodes = orch(rt, "SELECT node_code FROM workflow_node WHERE tenant_id=%s ORDER BY node_code", (ACME,))
    assert [n["node_code"] for n in nodes] == ["act", "finish", "think", "wait"]


# ------------------------------------------------------------------------------------------------- runs
def test_a_task_is_thought_through_with_tools_and_answered(rt):
    rid = give(rt, "buyer", "How much SKU-1001 is available at DC-CHI?\n" + AVAIL)
    assert run(rt, rid)["status"] == "QUEUED"
    drain(rt)
    r = run(rt, rid)
    assert r["status"] == "COMPLETED", r
    assert kinds(r)[:2] == ["TASK", "STATUS"]
    assert {"THINKING", "MESSAGE", "MODEL_CALL", "TOOL_CALL", "TOOL_RESULT", "FINAL"} <= set(kinds(r))
    assert '"available": 42' in r["summary"] and r["inputTokens"] == 2000 and r["outputTokens"] == 200 and r["steps"] == 2
    assert len(r["modelCalls"]) == 2 and all(m["llmRequestId"] for m in r["modelCalls"])
    assert [t["tool"] for t in r["toolCalls"]] == ["get_item_availability"] and r["toolCalls"][0]["server"] == "inventory"
    assert r["checkpoints"] >= 3 and r["attempts"] == 1 and [h["status"] for h in r["history"]] == ["QUEUED", "RUNNING", "COMPLETED"]
    assert [n["node"] for n in r["nodes"]] == ["think", "act", "think"]
    # Claude saw the employee's instructions, the tools and ask_colleague; the tool call carried the employee's own token
    turn = rt["brain"].turns[-1]
    assert "Riley" in turn.system and "inventory-controller (Kai" in turn.system and turn.agent_version == 1
    assert "ask_colleague" in [t["name"] for t in turn.tools] and turn.token == "agent:scm-agent-acme-buyer"
    assert turn.messages[1]["content"][0]["type"] == "thinking"      # the assistant turn goes back unchanged
    assert rt["tools"].calls[-1][3] == "agent:scm-agent-acme-buyer"
    events = [e["event_type"] for e in orch(rt, "SELECT event_type FROM outbox_event WHERE aggregate_type='AgentRun' AND aggregate_id="
                                                "(SELECT id FROM agent_run WHERE run_uuid=UUID_TO_BIN(%s)) ORDER BY aggregate_version", (rid,))]
    assert events == ["AgentRunQueued", "AgentRunStarted", "AgentRunCompleted"]
    stored = json.loads(orch(rt, "SELECT payload FROM outbox_event WHERE event_type='AgentRunCompleted' AND aggregate_id="
                             "(SELECT id FROM agent_run WHERE run_uuid=UUID_TO_BIN(%s))", (rid,))[0]["payload"])
    audit = stored["audit"]
    assert audit["category"] == "AI" and audit["ai"]["agentId"] == "scm-agent-acme-buyer" and audit["ai"]["executionId"] == rid


def test_a_proposal_waits_for_the_person_and_the_run_finishes_with_the_outcome(rt):
    rid = give(rt, "buyer", "Order more SKU-1001 for DC-CHI.\n" + PROPOSE)
    drain(rt)
    r = run(rt, rid)
    assert r["status"] == "WAITING_APPROVAL", r
    assert kinds(r)[-2:] == ["PROPOSAL", "WAITING"]
    receipt = rt["tools"].receipts[-1]
    wait = r["events"][-1]["detail"]
    assert wait["inboxUrl"].endswith("/ui/requests/" + receipt["approvalId"]) and r["approvalWaits"][0]["status"] == "WAITING"
    # a person approves: the run hears it but keeps waiting until the inbox has carried it out
    assert "APPROVED" in inbox_event(rt, "ApprovalRequestApproved", receipt["proposalId"], decidedBy="acme.buyer", note="ok")
    assert drain(rt) == 0 and run(rt, rid)["status"] == "WAITING_APPROVAL"
    out = inbox_event(rt, "ApprovalActionExecuted", receipt["proposalId"], executedBy="acme.buyer", resultRef="purchase order PO-000777 (DRAFT)")
    assert "run resumes" in out
    drain(rt)
    r = run(rt, rid)
    assert r["status"] == "COMPLETED", r
    decision = [e for e in r["events"] if e["kind"] == "DECISION"]
    assert len(decision) == 2 and decision[-1]["detail"]["resultUrl"].endswith("/ui/orders/PO-000777")
    assert "EXECUTED" in r["summary"] and "PO-000777" in r["summary"]
    assert r["approvalWaits"][0]["decision"] == "EXECUTED" and r["approvalWaits"][0]["decidedBy"] == "acme.buyer"
    assert orch(rt, "SELECT result FROM business_outcome WHERE command_uuid=UUID_TO_BIN(%s)", (receipt["proposalId"],))[0]["result"] == "EXECUTED"
    assert [h["status"] for h in r["history"]] == ["QUEUED", "RUNNING", "WAITING_APPROVAL", "RUNNING", "COMPLETED"]
    # the same event again changes nothing
    assert inbox_event(rt, "ApprovalActionExecuted", receipt["proposalId"]).startswith("ignored")


def test_a_rejection_and_a_withdrawal_end_the_wait(rt):
    rid = give(rt, "buyer", "Order SKU-1001.\n" + PROPOSE)
    drain(rt)
    inbox_event(rt, "ApprovalRequestRejected", rt["tools"].receipts[-1]["proposalId"], decidedBy="acme.buyer", note="too many")
    drain(rt)
    r = run(rt, rid)
    assert r["status"] == "COMPLETED" and "REJECTED" in r["summary"] and "too many" in r["summary"]
    rid2 = give(rt, "buyer", "Order SKU-1001.\n" + PROPOSE)
    drain(rt)
    pid = rt["tools"].receipts[-1]["proposalId"]
    e = {"eventId": str(uuid.uuid4()), "eventType": "ProposalWithdrawn", "tenantId": ACME, "payload": {"key": pid}}
    assert "WITHDRAWN" in apply_decision_event(rt["ctx"].runtime, json.dumps(e), GATEWAY, PROPOSALS)
    drain(rt)
    assert "WITHDRAWN" in run(rt, rid2)["summary"]


def test_an_employee_asks_a_colleague_and_uses_the_answer(rt):
    q = json.dumps({"colleague": "inventory-controller", "question": "Any holds on SKU-1001?\ndo:list_inventory_holds {\"itemCode\": \"SKU-1001\"}"})
    rid = give(rt, "buyer", "Should we order SKU-1001? Ask Kai about holds.\ndo:ask_colleague " + q)
    rt["ctx"].runtime.work_once("w")                          # the buyer thinks and asks
    r = run(rt, rid)
    assert r["status"] == "WAITING_COLLEAGUE" and kinds(r)[-2:] == ["COLLEAGUE_ASK", "WAITING"]
    child_id = r["children"][0]["runId"]
    child = run(rt, child_id)
    assert child["parentRunId"] == rid and child["trigger"] == "COLLEAGUE" and child["agent"]["code"] == "inventory-controller"
    assert child["initiator"] == "scm-agent-acme-buyer"
    drain(rt)                                                 # Kai answers, then the buyer resumes
    child, r = run(rt, child_id), run(rt, rid)
    assert child["status"] == "COMPLETED" and r["status"] == "COMPLETED", (child, r)
    assert "list_inventory_holds" in r["summary"] and "Kai" in r["summary"]
    assert "COLLEAGUE_ANSWER" in kinds(r)
    kai_turn = next(t for t in rt["brain"].turns if t.run_uuid == child_id)
    assert "question from a colleague" in kai_turn.system and kai_turn.token == "agent:scm-agent-acme-inventory-controller"
    assert "ask_colleague" not in [t["name"] for t in kai_turn.tools]   # Kai may ask the buyer, but the buyer is already in the chain


def test_tools_and_colleagues_outside_the_employees_grant_are_refused(rt):
    rid = give(rt, "buyer", 'Hold an order.\ndo:propose_order_hold {"orderNumber": "SO-1"}\n'
                            'do:ask_colleague {"colleague": "order-desk", "question": "anything?"}')
    drain(rt)
    r = run(rt, rid)
    assert r["status"] == "COMPLETED"
    assert "not one of your tools" in r["summary"] and "not a colleague you can ask" in r["summary"]
    assert not any(c[1] == "propose_order_hold" for c in rt["tools"].calls)


def test_a_tool_error_goes_back_to_claude(rt):
    rid = give(rt, "buyer", 'do:get_item_availability {"fail": true}')
    drain(rt)
    r = run(rt, rid)
    assert r["status"] == "COMPLETED" and "NO_GRANT" in r["summary"] and r["toolCalls"][0]["isError"]


def test_a_refused_claude_call_fails_the_run(rt):
    rid = give(rt, "buyer", "Anything at all. fail:BUDGET_EXHAUSTED")
    drain(rt)
    r = run(rt, rid)
    assert r["status"] == "FAILED" and r["errorCode"] == "BUDGET_EXHAUSTED" and "budget is used up" in r["errorMessage"]
    assert r["modelCalls"][0]["status"] == "FAILED"
    assert orch(rt, "SELECT reason FROM run_incident WHERE run_id=(SELECT id FROM agent_run WHERE run_uuid=UUID_TO_BIN(%s))", (rid,))[0]["reason"] == "BUDGET_EXHAUSTED"


def test_cancel_a_waiting_run(rt):
    rid = give(rt, "buyer", "Order.\n" + PROPOSE)
    drain(rt)
    assert api(rt, "POST", f"/api/v1/runs/{rid}/cancel", "acme.viewer", {"reason": "x"}).status_code == 403
    r = api(rt, "POST", f"/api/v1/runs/{rid}/cancel", "acme.operator", {"reason": "changed my mind"})
    assert r.status_code == 200 and r.json()["status"] == "CANCELLED", r.text
    r = run(rt, rid)
    assert r["approvalWaits"][0]["status"] == "CANCELLED" and r["errorMessage"] == "changed my mind"
    assert api(rt, "POST", f"/api/v1/runs/{rid}/cancel", "acme.operator", {}).json()["errorCode"] == "RUN_FINISHED"
    # a decision arriving later finds no waiting run
    assert inbox_event(rt, "ApprovalActionExecuted", rt["tools"].receipts[-1]["proposalId"]).startswith("ignored")
    drain(rt)


def test_a_queued_run_cancelled_before_a_worker_takes_it(rt):
    rid = give(rt, "buyer", "Anything.\n" + AVAIL)
    api(rt, "POST", f"/api/v1/runs/{rid}/cancel", "acme.operator", {"reason": "oops"})
    drain(rt)
    assert run(rt, rid)["status"] == "CANCELLED"


# ------------------------------------------------------------------------------------------------- failures and time
def test_a_dead_workers_run_is_picked_up_again_from_its_checkpoint(rt):
    rt_ = rt["ctx"].runtime
    rid = give(rt, "buyer", "Check.\n" + AVAIL)
    claim = rt_._claim("dying-worker")                       # a worker takes it and dies before doing anything
    assert claim is not None and claim.fence >= 1
    assert drain(rt) == 0                                    # the queue entry is claimed: nobody else takes it
    orch(rt, "UPDATE run_lease SET expires_at=%s WHERE run_id=(SELECT id FROM agent_run WHERE run_uuid=UUID_TO_BIN(%s))",
         (now_utc() - timedelta(seconds=1), rid))
    assert rt_.sweep()["requeued"] == 1
    drain(rt)
    r = run(rt, rid)
    assert r["status"] == "COMPLETED" and r["attempts"] == 2 and r["fenceToken"] == claim.fence + 1


def test_the_old_workers_lease_is_fenced_off(rt):
    from agent_runtime.runs import LeaseLost, RunContext
    rt_ = rt["ctx"].runtime
    give(rt, "buyer", "Check.\n" + AVAIL)
    old = rt_._claim("old-worker")
    orch(rt, "UPDATE run_lease SET fence_token=fence_token+1 WHERE run_id=%s", (old.run["id"],))   # someone else took over
    p = rt["ctx"].registry.profile(ACME, "buyer")
    ctx = RunContext(rt_, old, p, rt["ctx"].registry.profile_by_version(ACME, old.run["agent_version_ref"]), "old-worker")
    with pytest.raises(LeaseLost):
        ctx.check()
    orch(rt, "UPDATE run_lease SET expires_at=%s WHERE run_id=%s", (now_utc() - timedelta(seconds=1), old.run["id"]))
    rt_.sweep()
    drain(rt)


def test_an_unanswered_proposal_expires_and_a_late_run_times_out(rt):
    rid = give(rt, "buyer", "Order.\n" + PROPOSE)
    drain(rt)
    orch(rt, "UPDATE approval_wait SET expires_at=%s WHERE proposal_uuid=UUID_TO_BIN(%s)", (now_utc() - timedelta(seconds=1), rt["tools"].receipts[-1]["proposalId"]))
    assert rt["ctx"].runtime.sweep()["expiredWaits"] == 1
    drain(rt)
    r = run(rt, rid)
    assert r["status"] == "COMPLETED" and "EXPIRED" in r["summary"]
    rid2 = give(rt, "buyer", "Order.\n" + PROPOSE)
    drain(rt)
    orch(rt, "UPDATE agent_run SET started_at=%s, deadline_at=%s WHERE run_uuid=UUID_TO_BIN(%s)",
         (now_utc() - timedelta(minutes=2), now_utc() - timedelta(seconds=1), rid2))
    assert rt["ctx"].runtime.sweep()["timedOut"] == 1
    assert run(rt, rid2)["status"] == "TIMED_OUT"


# ------------------------------------------------------------------------------------------------- governance
def test_governors_pause_resume_and_change_an_employee(rt):
    rv = api(rt, "GET", "/api/v1/agents/order-desk", "acme.viewer").json()["rowVersion"]
    assert api(rt, "POST", "/api/v1/agents/order-desk/pause", "acme.operator", {"reason": "nope"}).status_code == 403
    r = api(rt, "POST", "/api/v1/agents/order-desk/pause", "acme.governor", {"reason": "review week", "rowVersion": str(rv)})   # JSON clients send it either way
    assert r.status_code == 200 and r.json()["status"] == "PAUSED", r.text
    r = api(rt, "POST", "/api/v1/agents/order-desk/runs", "acme.operator", {"task": "Look at backorders please"})
    assert r.status_code == 409 and r.json()["errorCode"] == "AGENT_PAUSED"
    assert api(rt, "POST", "/api/v1/agents/order-desk/resume", "acme.governor", {"reason": "done", "rowVersion": rv}).status_code == 409   # stale row version
    assert api(rt, "POST", "/api/v1/agents/order-desk/resume", "acme.governor", {"reason": "done"}).json()["status"] == "ACTIVE"
    card = api(rt, "GET", "/api/v1/agents/buyer", "acme.viewer").json()
    body = {"instructions": card["instructions"] + "\nAlways answer in one paragraph.", "effort": "high", "maxSteps": 12, "maxRuntimeSeconds": 600,
            "maxParallelRuns": 2, "reason": "shorter answers", "rowVersion": card["rowVersion"]}
    bad = api(rt, "PUT", "/api/v1/agents/buyer", "acme.governor", dict(body, maxSteps=99))
    assert bad.status_code == 400 and bad.json()["violations"][0]["field"] == "maxSteps"
    r = api(rt, "PUT", "/api/v1/agents/buyer", "acme.governor", body)
    assert r.status_code == 200 and r.json()["version"] == 2 and r.json()["effort"] == "high", r.text
    d = api(rt, "GET", "/api/v1/agents/buyer", "acme.viewer").json()
    assert [v["version"] for v in d["versions"]][:2] == [2, 1] and d["versions"][0]["active"] and d["limits"]["maxSteps"] == 12
    rid = give(rt, "buyer", "Check.\n" + AVAIL)
    drain(rt)
    assert run(rt, rid)["agentVersion"] == 2 and rt["brain"].turns[-1].effort == "high" and "one paragraph" in rt["brain"].turns[-1].system
    assert api(rt, "POST", "/api/v1/agents/buyer/identity-check", "acme.governor").json()["status"] == "HEALTHY"
    types = {e["event_type"] for e in rt["ctx"].registry_db.all("SELECT event_type FROM outbox_event")}
    assert {"AiEmployeePaused", "AiEmployeeResumed", "AiEmployeeVersionDeployed"} <= types


# ------------------------------------------------------------------------------------------------- the API's rules
def test_who_may_do_what(rt):
    assert api(rt, "GET", "/api/v1/agents", None).status_code == 401
    assert api(rt, "GET", "/api/v1/agents", "acme.nobody").status_code == 403
    r = api(rt, "GET", "/api/v1/agents", "acme.agent")
    assert r.status_code == 403 and "AI agents" in r.json()["detail"]
    assert api(rt, "POST", "/api/v1/agents/buyer/runs", "acme.viewer", {"task": "do something"}).status_code == 403
    assert api(rt, "POST", "/api/v1/agents/buyer/runs", "acme.buyer", {"task": "Check.\n" + AVAIL}).status_code == 202   # Riley works for buyers
    assert api(rt, "POST", "/api/v1/agents/order-desk/runs", "acme.buyer", {"task": "Check backorders"}).status_code == 403
    r = api(rt, "POST", "/api/v1/agents/buyer/runs", "acme.operator", {"task": "hi"})
    assert r.status_code == 400 and r.json()["violations"][0]["field"] == "task"
    assert api(rt, "POST", "/api/v1/agents/nobody/runs", "acme.operator", {"task": "hello there"}).status_code == 404
    me = api(rt, "GET", "/api/v1/me", "acme.buyer").json()
    assert me["mayGiveTasksTo"] == ["buyer"] and not me["canGovern"]
    drain(rt)
    acme_run = api(rt, "GET", "/api/v1/runs?size=1", "acme.viewer").json()["content"][0]["runId"]
    assert api(rt, "GET", f"/api/v1/runs/{acme_run}", "globex.operator").status_code == 404
    assert api(rt, "GET", "/api/v1/runs/not-a-uuid", "acme.viewer").status_code == 404
    assert api(rt, "GET", "/api/v1/runs", "platform.support").json()["errorCode"] == "TENANT_REQUIRED"
    assert api(rt, "GET", "/api/v1/runs", "platform.support", headers={"X-Tenant-Id": ACME}).json()["totalElements"] > 0
    assert api(rt, "POST", "/api/v1/agents/buyer/runs", "platform.admin", {"task": "Check things"}, headers={"X-Tenant-Id": ACME}).status_code == 403
    assert api(rt, "GET", "/api/v1/runs", "acme.viewer", headers={"X-Tenant-Id": GLOBEX}).json()["errorCode"] == "TENANT_MISMATCH"
    assert api(rt, "GET", "/api/v1/runs?status=NOPE", "acme.viewer").status_code == 400
    page = api(rt, "GET", "/api/v1/runs?agent=buyer&status=COMPLETED&size=2", "acme.viewer").json()
    assert page["size"] == 2 and all(x["status"] == "COMPLETED" and x["agent"]["code"] == "buyer" for x in page["content"])
    ev = api(rt, "GET", f"/api/v1/runs/{acme_run}/events?after=2", "acme.viewer").json()
    assert all(e["seq"] > 2 for e in ev["events"])
    o = api(rt, "GET", "/api/v1/overview", "acme.viewer").json()
    assert len(o["agents"]) == 4 and o["recent"]
    assert api(rt, "GET", "/api/v1/tenants", "platform.support").status_code == 200
    r = api(rt, "GET", "/api/v1/nothing", "acme.viewer")
    assert r.status_code == 404 and r.headers["content-type"].startswith("application/problem+json")


def test_a_repeated_start_returns_the_first_run(rt):
    task = {"task": "Case 1: review count difference 71"}
    h = {"Idempotency-Key": "case-1-attempt-1"}
    a = api(rt, "POST", "/api/v1/agents/inventory-controller/runs", "acme.workers", task, h)
    b = api(rt, "POST", "/api/v1/agents/inventory-controller/runs", "acme.workers", task, h)
    assert a.status_code == b.status_code == 202 and a.json()["runId"] == b.json()["runId"]
    assert a.headers["Idempotent-Replayed"] == "false" and b.headers["Idempotent-Replayed"] == "true"
    r = api(rt, "POST", "/api/v1/agents/inventory-controller/runs", "acme.workers", {"task": "Case 2: another one"}, h)
    assert r.status_code == 409 and r.json()["errorCode"] == "IDEMPOTENCY_KEY_REUSED"
    other = api(rt, "POST", "/api/v1/agents/inventory-controller/runs", "acme.operator", task, h)      # keys belong to their caller
    assert other.status_code == 202 and other.json()["runId"] != a.json()["runId"]
    assert api(rt, "POST", "/api/v1/agents/inventory-controller/runs", "acme.workers", task, {"Idempotency-Key": "a b"}).status_code == 400
    drain(rt)
    done = run(rt, a.json()["runId"], "acme.workers")
    assert done["trigger"] == "WORKER" and done["initiator"] == "scm-ai-workers-acme" and done["status"] == "COMPLETED"


def test_the_worker_service_gives_cases_and_nothing_else(rt):
    me = api(rt, "GET", "/api/v1/me", "acme.workers").json()
    assert not me["canGovern"] and "inventory-controller" in me["mayGiveTasksTo"]
    assert api(rt, "POST", "/api/v1/agents/buyer/pause", "acme.workers", {"reason": "no"}).status_code == 403
    assert api(rt, "PUT", "/api/v1/agents/buyer", "acme.workers", {"reason": "no"}).status_code == 403
    assert api(rt, "GET", "/api/v1/runs", "acme.workers", headers={"X-Tenant-Id": GLOBEX}).json()["errorCode"] == "TENANT_MISMATCH"


def test_evidence_is_append_only(rt):
    import pymysql
    for sql in ("UPDATE run_event SET title='x' LIMIT 1", "DELETE FROM run_history LIMIT 1", "UPDATE business_outcome SET result='x' LIMIT 1"):
        with pytest.raises(pymysql.err.OperationalError):
            orch(rt, sql)
    with pytest.raises(pymysql.err.OperationalError):
        rt["ctx"].registry_db.all("UPDATE agent_review SET decision='x' LIMIT 1")


def test_tenant_events_are_applied(rt):
    s = rt["ctx"].settings
    tid = str(uuid.uuid4())
    e = {"eventId": str(uuid.uuid4()), "eventType": "TenantActivated", "aggregateType": "Tenant", "aggregateVersion": 3,
         "payload": {"tenantId": tid, "tenantCode": "INITECH", "status": "ACTIVE"}}
    assert apply_platform_event(s, rt["ctx"].registry_db, rt["ctx"].orch_db, json.dumps(e)) == "INITECH: None -> ACTIVE"
    assert apply_platform_event(s, rt["ctx"].registry_db, rt["ctx"].orch_db, json.dumps(e)) == "duplicate"
    assert rt["ctx"].registry.tenant(tid)["status"] == "ACTIVE"
    assert orch(rt, "SELECT COUNT(*) AS n FROM workflow_node WHERE tenant_id=%s", (tid,))[0]["n"] == 4
    assert rt["ctx"].registry.profiles(tid) == []
    assert apply_platform_event(s, rt["ctx"].registry_db, rt["ctx"].orch_db, "not json").startswith("ignored")


# ------------------------------------------------------------------------------------------------- the UI
def test_ui_pages_render_and_the_chat_starts_a_run(rt):
    csrf = signed_in(rt, "acme.operator")
    c = rt["client"]
    for p in ("/ui/dashboard", "/ui/agents", "/ui/agents/buyer", "/ui/chat/buyer", "/ui/runs", "/ui/runs?agent=buyer&status=COMPLETED&mine=1",
              "/ui/guide", "/ui/me", "/"):
        r = c.get(p, follow_redirects=True)
        assert r.status_code == 200, (p, r.status_code, r.text[:800])
        assert "Content-Security-Policy" in r.headers and 'style="' not in r.text and "<script>" not in r.text, p
    r = c.post("/ui/chat/buyer", data={"_csrf": csrf, "task": "Check stock.\n" + PROPOSE}, follow_redirects=False)
    assert r.status_code == 302 and "/ui/runs/" in r.headers["location"]
    rid = r.headers["location"].rsplit("/", 1)[1]
    page = c.get(f"/ui/runs/{rid}")
    assert page.status_code == 200 and "Check stock." in page.text and 'data-run="' + rid in page.text and "/js/run-live.js" in page.text
    drain(rt)
    live = c.get(f"/ui/runs/{rid}/live.json?after=1").json()
    assert live["status"] == "WAITING_APPROVAL" and live["waiting"] and "Open it in the approval inbox" in live["eventsHtml"] and live["lastSeq"] > 1
    assert live["checkpoints"] > 0 and live["attempts"] == 1 and "propose_purchase_order" in live["toolsHtml"] and "infoHtml" not in live
    quiet = c.get(f"/ui/runs/{rid}/live.json?after={live['lastSeq']}").json()
    assert quiet["eventsHtml"] == "" and "toolsHtml" not in quiet
    assert "Watch every step" in c.get("/ui/chat/buyer").text
    assert c.post("/ui/chat/buyer", data={"task": "no csrf token here"}, follow_redirects=False).status_code in (400, 403)
    r = c.post(f"/ui/runs/{rid}/cancel", data={"_csrf": csrf, "reason": "demo over"}, follow_redirects=True)
    assert r.status_code == 200 and "CANCELLED" in r.text
    # a page that was open when the run ended gets the whole panel: the end time, no cancel form, the next-task button
    info = c.get(f"/ui/runs/{rid}/live.json?after={live['lastSeq']}").json()["infoHtml"]
    assert "Cancel the run" not in info and "another task" in info
    assert re.search(r"<dt>Ended</dt><dd>.*?\d{4}-\d\d-\d\d \d\d:\d\d:\d\d", info)
    assert c.get("/js/run-live.js").status_code == 200 and c.get("/css/agent-runtime.css").status_code == 200
    c.cookies.clear()
    assert c.get(f"/ui/runs/{rid}/live.json").status_code == 401


def test_ui_governance_forms(rt):
    csrf = signed_in(rt, "acme.governor")
    c = rt["client"]
    r = c.post("/ui/agents/inventory-controller/pause", data={"_csrf": csrf, "reason": "checking"}, follow_redirects=True)
    assert r.status_code == 200 and "is paused" in r.text
    assert "takes no new tasks" in c.get("/ui/chat/inventory-controller").text
    r = c.post("/ui/agents/inventory-controller/resume", data={"_csrf": csrf, "reason": "ok"}, follow_redirects=True)
    assert "3 to 500 characters" in r.text                                   # refused, shown as a message
    r = c.post("/ui/agents/inventory-controller/resume", data={"_csrf": csrf, "reason": "review done"}, follow_redirects=True)
    assert "active again" in r.text
    card = api(rt, "GET", "/api/v1/agents/inventory-controller", "acme.viewer").json()
    r = c.post("/ui/agents/inventory-controller/change", data={"_csrf": csrf, "instructions": card["instructions"] + "\nBe brief.", "effort": "low",
                                                               "maxSteps": "10", "maxRuntimeSeconds": "300", "maxParallelRuns": "2", "reason": "brief",
                                                               "rowVersion": str(card["rowVersion"])}, follow_redirects=True)
    assert r.status_code == 200 and "Version 2 of Kai is deployed" in r.text, r.text[:2000]
    r = c.post("/ui/agents/buyer/identity-check", data={"_csrf": csrf}, follow_redirects=True)
    assert "both gateway audiences" in r.text
    c.cookies.clear()
    signed_in(rt, "acme.viewer")
    assert "Deploy a new version" not in c.get("/ui/agents/buyer").text
    assert c.get("/ui/tenants").status_code == 403
    c.cookies.clear()
    signed_in(rt, "platform.support")
    assert c.get("/ui/tenants").status_code == 200 and "INITECH" in c.get("/ui/tenants").text
    assert c.get("/ui/dashboard").status_code == 200
    c.cookies.clear()


# ------------------------------------------------------------------------------------------------- schedules
def reg(rt, sql: str, args=()):
    return rt["ctx"].registry_db.all(sql, args)


def due_now(rt, schedule_id: int, minutes_ago: float = 1) -> None:
    with rt["ctx"].registry_db.tx() as cur:
        cur.execute("UPDATE agent_schedule SET next_run_at=%s WHERE id=%s", (now_utc() - timedelta(minutes=minutes_ago), schedule_id))


def test_when_a_schedule_is_due_next():
    from datetime import datetime, time as t, timezone
    from agent_runtime.schedules import describe, next_after, validate

    utc = timezone.utc
    every = {"frequency": "EVERY_N_MINUTES", "interval_minutes": 30, "time_zone": "UTC"}
    assert next_after(every, datetime(2027, 1, 4, 10, 3, 20, tzinfo=utc)) == datetime(2027, 1, 4, 10, 33, tzinfo=utc)
    anchor = datetime(2027, 1, 4, 8, 0, tzinfo=utc)       # seen late: the next due time keeps the rhythm of the anchor
    assert next_after(every, datetime(2027, 1, 4, 9, 10, tzinfo=utc), anchor) == datetime(2027, 1, 4, 9, 30, tzinfo=utc)
    hourly = {"frequency": "HOURLY", "at_minute": 15, "time_zone": "Asia/Kolkata"}  # UTC+05:30: local :15 is UTC :45
    assert next_after(hourly, datetime(2027, 1, 4, 10, 50, tzinfo=utc)) == datetime(2027, 1, 4, 11, 45, tzinfo=utc)
    assert next_after(hourly, datetime(2027, 1, 4, 10, 40, tzinfo=utc)) == datetime(2027, 1, 4, 10, 45, tzinfo=utc)
    daily = {"frequency": "DAILY", "at_time": t(8, 0), "time_zone": "America/Chicago"}
    assert next_after(daily, datetime(2027, 1, 4, 15, 0, tzinfo=utc)) == datetime(2027, 1, 5, 14, 0, tzinfo=utc)      # CST = UTC-6
    assert next_after(daily, datetime(2027, 3, 14, 15, 0, tzinfo=utc)) == datetime(2027, 3, 15, 13, 0, tzinfo=utc)    # CDT = UTC-5
    week = {"frequency": "WEEKDAYS", "at_time": t(8, 0), "time_zone": "America/Chicago"}
    assert next_after(week, datetime(2027, 1, 8, 15, 0, tzinfo=utc)) == datetime(2027, 1, 11, 14, 0, tzinfo=utc)      # Friday -> Monday
    assert describe(week) == "Weekdays (Mon-Fri) at 08:00 (America/Chicago)" and describe(every) == "Every 30 minutes (UTC)"
    _, v = validate({"name": "x", "task": "do", "frequency": "MONTHLY", "timeZone": "Mars/Base"})
    assert {e["field"] for e in v} == {"name", "task", "frequency", "timeZone"}
    _, v = validate({"name": "Every few", "task": "Check stock.", "frequency": "EVERY_N_MINUTES", "intervalMinutes": "3"})
    assert [e["field"] for e in v] == ["intervalMinutes"]
    _, v = validate({"name": "Late", "task": "Check stock.", "frequency": "DAILY", "atTime": "24:00"})
    assert [e["field"] for e in v] == ["atTime"]


def test_seeded_schedules_are_switched_off_and_follow_the_active_version(rt):
    items = api(rt, "GET", "/api/v1/schedules", "acme.viewer").json()
    assert [(s["agent"]["code"], s["name"]) for s in items] == [("buyer", "Morning stock check"), ("order-desk", "Backorder review"),
                                                               ("inventory-controller", "Holds review"), ("wave-planner", "Waiting orders review")]
    assert all(not s["enabled"] and s["nextRunAt"] is None and s["lastOutcome"] is None for s in items)
    assert items[0]["when"] == "Weekdays (Mon-Fri) at 08:00 (America/Chicago)"
    assert api(rt, "GET", "/api/v1/schedules", "globex.operator").json() == []
    assert [s["name"] for s in api(rt, "GET", "/api/v1/agents/order-desk/schedules", "acme.buyer").json()] == ["Backorder review"]
    # Kai got version 2 in an earlier test: its schedule names the active deployment
    rows = reg(rt, "SELECT s.deployment_id, a.deployment_id AS active FROM agent_schedule s JOIN active_deployment a ON a.tenant_id=s.tenant_id "
                   "AND a.agent_id=s.agent_id WHERE s.tenant_id=%s", (ACME,))
    assert rows and all(r["deployment_id"] == r["active"] for r in rows)
    from agent_runtime.background import provision
    rt_settings = rt["ctx"].settings
    assert provision(rt_settings, rt["ctx"].registry_db, rt["ctx"].orch_db, ACME, "ACME") == 0      # seeding again adds nothing


def test_only_ai_governance_manages_schedules(rt):
    body = {"name": "Every five", "task": AVAIL, "frequency": "EVERY_N_MINUTES", "intervalMinutes": 5, "timeZone": "UTC", "reason": "test"}
    for who in ("acme.operator", "acme.viewer", "acme.buyer", "platform.support"):
        assert api(rt, "POST", "/api/v1/agents/inventory-controller/schedules", who, body, {"X-Tenant-Id": ACME}).status_code == 403, who
    r = api(rt, "POST", "/api/v1/agents/inventory-controller/schedules", "acme.governor", {**body, "reason": ""})
    assert r.status_code == 400 and [v["field"] for v in r.json()["violations"]] == ["reason"]
    r = api(rt, "POST", "/api/v1/agents/inventory-controller/schedules", "acme.governor", body)
    assert r.status_code == 201, r.text
    s = r.json()
    assert not s["enabled"] and s["nextRunAt"] is None and s["number"] == 2 and r.headers["Location"].endswith(str(s["scheduleId"]))
    assert api(rt, "POST", "/api/v1/agents/inventory-controller/schedules", "acme.governor", body).json()["errorCode"] == "SCHEDULE_NAME_TAKEN"
    sid = s["scheduleId"]
    for path in ("enable", "disable", "archive", "run-now"):
        assert api(rt, "POST", f"/api/v1/schedules/{sid}/{path}", "acme.operator", {"reason": "try"}).status_code == 403
    assert api(rt, "POST", f"/api/v1/schedules/{sid}/enable", "acme.governor", {"reason": "switch on", "rowVersion": s["rowVersion"] + 5}).status_code == 409
    on = api(rt, "POST", f"/api/v1/schedules/{sid}/enable", "acme.governor", {"reason": "switch on", "rowVersion": s["rowVersion"]}).json()
    assert on["enabled"] and on["nextRunAt"] and on["nextRunLocal"]
    assert api(rt, "POST", f"/api/v1/schedules/{sid}/enable", "acme.governor", {"reason": "switch on"}).json()["errorCode"] == "NO_CHANGE"
    ch = api(rt, "PUT", f"/api/v1/schedules/{sid}", "acme.governor", {"frequency": "HOURLY", "atMinute": 30, "reason": "hourly", "rowVersion": on["rowVersion"]})
    assert ch.status_code == 200 and ch.json()["when"] == "Every hour at :30 (UTC)" and ch.json()["nextRunAt"][14:16] == "30"
    assert api(rt, "PUT", f"/api/v1/schedules/{sid}", "acme.governor", {"reason": "same again"}).json()["errorCode"] == "NO_CHANGE"
    assert api(rt, "GET", f"/api/v1/schedules/{sid}", "globex.operator").status_code == 404
    assert api(rt, "GET", "/api/v1/schedules/abc", "acme.viewer").status_code == 404
    off = api(rt, "POST", f"/api/v1/schedules/{sid}/disable", "acme.governor", {"reason": "stop"}).json()
    assert not off["enabled"] and off["nextRunAt"] is None
    arch = api(rt, "POST", f"/api/v1/schedules/{sid}/archive", "acme.governor", {"reason": "done"}).json()
    assert arch["status"] == "ARCHIVED"
    assert api(rt, "PUT", f"/api/v1/schedules/{sid}", "acme.governor", {"name": "Again", "reason": "x y"}).json()["errorCode"] == "SCHEDULE_ARCHIVED"
    assert sid not in [x["scheduleId"] for x in api(rt, "GET", "/api/v1/schedules", "acme.viewer").json()]
    assert sid in [x["scheduleId"] for x in api(rt, "GET", "/api/v1/schedules?archived=true", "acme.viewer").json()]
    audit = reg(rt, "SELECT operation, changed_fields FROM business_audit WHERE entity_type='AgentSchedule' AND entity_id=%s ORDER BY audit_id", (sid,))
    assert [a["operation"] for a in audit] == ["CREATE", "UPDATE", "UPDATE", "UPDATE", "DEACTIVATE"]
    events = [r["event_type"] for r in reg(rt, "SELECT event_type FROM outbox_event WHERE aggregate_type='AgentSchedule' AND aggregate_id=%s ORDER BY occurred_at, aggregate_version", (sid,))]
    assert events == ["AgentScheduleCreated", "AgentScheduleEnabled", "AgentScheduleChanged", "AgentScheduleDisabled", "AgentScheduleArchived"]


def test_a_due_schedule_starts_one_run_and_never_piles_up(rt):
    sched = rt["ctx"].schedules
    s = api(rt, "POST", "/api/v1/agents/inventory-controller/schedules", "acme.governor",
            {"name": "Quarter hour check", "task": "Quarter-hour check.\n" + AVAIL, "frequency": "EVERY_N_MINUTES", "intervalMinutes": 15,
             "timeZone": "America/Chicago", "enabled": True, "reason": "test"}).json()
    sid = s["scheduleId"]
    assert sched.tick()["STARTED"] == 0                     # not due yet
    due_now(rt, sid)
    assert sched.tick()["STARTED"] == 1
    assert sched.tick()["STARTED"] == 0                     # the due time moved on: it fires once
    g = api(rt, "GET", f"/api/v1/schedules/{sid}", "acme.viewer").json()
    rid = g["lastRunId"]
    assert g["lastOutcome"] == "STARTED" and g["startedCount"] == 1 and g["fires"][0]["runId"] == rid and g["fires"][0]["kind"] == "SCHEDULED"
    assert g["nextRunAt"] > now_utc().isoformat()
    row = orch(rt, "SELECT trigger_type, initiator_subject FROM agent_run WHERE run_uuid=%s", (uuid.UUID(rid).bytes,))[0]
    assert row == {"trigger_type": "SCHEDULE", "initiator_subject": "Schedule: Quarter hour check"}
    assert orch(rt, "SELECT scope_ref FROM run_scope WHERE scope_type='SCHEDULE' AND run_id=(SELECT id FROM agent_run WHERE run_uuid=%s)",
                (uuid.UUID(rid).bytes,)) == [{"scope_ref": str(sid)}]
    due_now(rt, sid)                                        # due again before the first run ran: skipped, not stacked
    assert sched.tick()["SKIPPED_STILL_RUNNING"] == 1
    drain(rt)
    r = run(rt, rid)
    assert r["status"] == "COMPLETED" and r["events"][0]["title"] == "Task from Schedule: Quarter hour check"
    assert "get_item_availability" in [c["tool"] for c in r["toolCalls"]]
    due_now(rt, sid, minutes_ago=30)                        # the runtime was down: not run late
    assert sched.tick()["MISSED"] == 1
    assert api(rt, "POST", "/api/v1/agents/inventory-controller/pause", "acme.governor", {"reason": "schedule test"}).status_code == 200
    due_now(rt, sid)
    assert sched.tick()["SKIPPED_PAUSED"] == 1
    assert api(rt, "POST", f"/api/v1/schedules/{sid}/run-now", "acme.governor").json()["errorCode"] == "AGENT_PAUSED"
    assert api(rt, "POST", "/api/v1/agents/inventory-controller/resume", "acme.governor", {"reason": "schedule test done"}).status_code == 200
    g = api(rt, "GET", f"/api/v1/schedules/{sid}", "acme.viewer").json()
    assert [f["outcome"] for f in g["fires"]] == ["SKIPPED_PAUSED", "MISSED", "SKIPPED_STILL_RUNNING", "STARTED"]
    assert g["startedCount"] == 1 and g["skippedCount"] == 3
    with pytest.raises(Exception, match="append-only"):
        with rt["ctx"].registry_db.tx() as cur:
            cur.execute("UPDATE agent_schedule_fire SET detail='x' WHERE schedule_id=%s", (sid,))
    api(rt, "POST", f"/api/v1/schedules/{sid}/disable", "acme.governor", {"reason": "test over"})


def test_run_now_starts_a_switched_off_schedule(rt):
    seeded = next(s for s in api(rt, "GET", "/api/v1/schedules", "acme.viewer").json() if s["name"] == "Backorder review")
    assert not seeded["enabled"]
    r = api(rt, "POST", f"/api/v1/schedules/{seeded['scheduleId']}/run-now", "acme.governor")
    assert r.status_code == 202 and r.headers["Location"] == f"/api/v1/runs/{r.json()['runId']}"
    assert api(rt, "POST", f"/api/v1/schedules/{seeded['scheduleId']}/run-now", "acme.governor").json()["errorCode"] == "PREVIOUS_RUN_ACTIVE"
    drain(rt)
    g = api(rt, "GET", f"/api/v1/schedules/{seeded['scheduleId']}", "acme.viewer").json()
    assert not g["enabled"] and g["nextRunAt"] is None and g["fires"][0]["kind"] == "RUN_NOW" and "acme.governor" in g["fires"][0]["detail"]
    assert run(rt, g["lastRunId"])["status"] == "COMPLETED"


def test_ui_schedule_pages(rt):
    csrf = signed_in(rt, "acme.governor")
    c = rt["client"]
    page = c.get("/ui/schedules")
    assert page.status_code == 200 and "Morning stock check" in page.text and "New schedule" in page.text
    r = c.post("/ui/schedules", data={"_csrf": csrf, "agent": "buyer", "name": "Afternoon check", "task": "Check COLA-330-CAN at DC-CHI.",
                                      "frequency": "DAILY", "intervalMinutes": "60", "atMinute": "0", "atTime": "15:30", "timeZone": "America/Chicago",
                                      "reason": "afternoon too", "enabled": "on"}, follow_redirects=True)
    assert r.status_code == 200 and "is created and on: next run" in r.text and "Every day at 15:30 (America/Chicago)" in r.text, r.text[:1500]
    sid = int(re.search(r'action="/ui/schedules/(\d+)/disable"', r.text).group(1))
    rv = re.search(r'name="rowVersion" value="(\d+)"', r.text).group(1)
    r = c.post(f"/ui/schedules/{sid}/change", data={"_csrf": csrf, "name": "Afternoon check", "task": "Check COLA-330-CAN at DC-CHI.",
                                                    "frequency": "WEEKDAYS", "intervalMinutes": "60", "atMinute": "0", "atTime": "15:30",
                                                    "timeZone": "America/Chicago", "reason": "weekdays only", "rowVersion": rv}, follow_redirects=True)
    assert "Saved. Weekdays (Mon-Fri) at 15:30" in r.text
    r = c.post(f"/ui/schedules/{sid}/disable", data={"_csrf": csrf, "reason": "no"}, follow_redirects=True)
    assert "3 to 500 characters" in r.text
    r = c.post(f"/ui/schedules/{sid}/disable", data={"_csrf": csrf, "reason": "not needed"}, follow_redirects=True)
    assert "Switched off" in r.text
    r = c.post(f"/ui/schedules/{sid}/run-now", data={"_csrf": csrf}, follow_redirects=False)
    assert r.status_code == 302 and "/ui/runs/" in r.headers["location"]
    drain(rt)
    assert "Run now" in c.get(f"/ui/schedules/{sid}").text and "open the run" in c.get(f"/ui/schedules/{sid}").text
    assert "Afternoon check" in c.get("/ui/agents/buyer").text
    c.cookies.clear()
    signed_in(rt, "acme.operator")
    assert "New schedule" not in c.get("/ui/schedules").text and "Switch on" not in c.get(f"/ui/schedules/{sid}").text
    assert c.post(f"/ui/schedules/{sid}/enable", data={"_csrf": "x", "reason": "nope"}).status_code in (400, 403)
    c.cookies.clear()


def test_an_existing_employee_gets_the_catalogs_new_tools_as_a_new_version(rt):
    from agent_runtime.catalog import INVENTORY_CONTROLLER, config_hash, provision_registry
    db = rt["ctx"].registry_db

    def go_back(instructions=None):
        """The active version as it was before the count tools existed; `instructions`: a governor rewrote them."""
        with db.tx() as cur:
            cur.execute("SELECT v.id, v.configuration FROM agent_version v JOIN agent_deployment d ON d.tenant_id=v.tenant_id AND d.version_id=v.id "
                        "JOIN active_deployment a ON a.tenant_id=d.tenant_id AND a.deployment_id=d.id JOIN agent_definition x ON x.id=a.agent_id "
                        "WHERE x.tenant_id=%s AND x.agent_code='inventory-controller'", (ACME,))
            v = cur.fetchone()
            cfg = json.loads(v["configuration"])
            cfg["tools"] = cfg["tools"][:5]
            cfg["instructions"] = instructions or cfg["instructions"]
            cur.execute("UPDATE agent_version SET configuration=%s, artifact_hash=%s, created_by=%s WHERE id=%s",
                        (json.dumps(cfg), config_hash(cfg), "acme.ai.governor" if instructions else "agent-runtime", v["id"]))

    def provision():
        with db.tx() as cur:
            return provision_registry(cur, ACME, "ACME", "test")

    def kai():
        return api(rt, "GET", "/api/v1/agents/inventory-controller", "acme.viewer").json()

    before, limits = kai()["version"], kai()["limits"]
    assert provision() == 0 and kai()["version"] == before             # nothing new: nothing changes
    go_back()
    assert provision() == 1 and provision() == 0
    k = kai()
    assert k["version"] == before + 1 and len(k["tools"]) == len(INVENTORY_CONTROLLER.tools) and k["instructions"].strip() == INVENTORY_CONTROLLER.instructions.strip()
    assert k["limits"] == limits
    go_back("You are Kai. Our own words, written by the governor, stay in force whatever the catalog says.")
    assert provision() == 1
    assert kai()["instructions"].startswith("You are Kai. Our own words") and len(kai()["tools"]) == len(INVENTORY_CONTROLLER.tools)
