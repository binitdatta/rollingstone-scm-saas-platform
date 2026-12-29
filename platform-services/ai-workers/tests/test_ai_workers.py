"""ai-workers against its own MySQL test schema, with a stand-in inventory-service and agent-runtime that can stop, lose an
answer, pause Kai or run out of budget. Token "tok:<name>" is the person of that name."""
from __future__ import annotations

import dataclasses
import json
import re
import secrets
import time
import uuid
from datetime import datetime, timedelta, timezone

import pytest

from ai_workers import ui
from ai_workers.config import load_settings
from ai_workers.db import Database
from ai_workers.kai import Kai
from ai_workers.main import Context, create_flask
from ai_workers.migrations import migrate
from ai_workers.peers import PeerDown, PeerRefused, Peers
from ai_workers.security import Actor, AuthError

ACME, GLOBEX = "7c9e6679-7425-40de-944b-e07fc1f90ae7", "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
TEST_DB = "scm_ai_inventory_pytest_db"
K = "/api/v1/workers/inventory-controller"
PEOPLE = {
    "acme.inventory": (["inventory-controller"], ACME), "acme.governor": (["ai-governance-admin"], ACME), "acme.auditor": (["auditor"], ACME),
    "acme.viewer": (["tenant-viewer"], ACME), "acme.associate": (["warehouse-associate"], ACME), "acme.kai": (["ai-agent"], ACME),
    "globex.admin": (["tenant-admin"], GLOBEX), "platform.support": (["platform-support"], None), "platform.admin": (["platform-admin", "tenant-admin"], None),
}


def z(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).isoformat().replace("+00:00", "Z")


class World(Peers):
    """Inventory and agent-runtime, in memory, per tenant."""

    def __init__(self, settings):
        self.settings = settings
        self.n = 100                            # never reset: a number names one difference for ever
        self.reset()

    def reset(self):
        self.variances: dict[tuple, dict] = {}
        self.recons: dict[tuple, dict] = {}
        self.plans: dict[str, str] = {}
        self.runs: dict[str, dict] = {}
        self.keys: dict[str, tuple] = {}
        self.down: set[str] = set()
        self.lose_answer = False
        self.paused = False
        self.calls: list[tuple] = []
        self.mode = "LIVE"

    def modes(self):
        return {"providerMode": self.mode, **{p: "DOWN" if p in self.down else "UP" for p in ("inventory-service", "purchase-order-service", "supplier-service", "agent-runtime", "llm-gateway")}}

    # -- set up
    def variance(self, diff=-5, tenant=ACME, system=100, **kw) -> int:
        self.n += 1
        self.variances[tenant, self.n] = {
            "varianceId": self.n, "status": "OPEN", "planNumber": f"CNT-{self.n}", "planStatus": "RELEASED", "countType": "BLIND", "facilityCode": "DC-1",
            "locationCode": "A-01", "ownerCode": "ACME", "itemCode": f"ITEM-{self.n}", "lotCode": None, "uom": "EA", "round": 1, "counted": system + diff,
            "systemQty": system, "variance": diff, "countedBy": "acme.associate", "countedAt": z(datetime.now(timezone.utc)), "adjustmentNumber": None,
            "adjustmentStatus": None, "canAccept": True, "canRecount": True, **kw}
        return self.n

    def recon(self, diff=20, item="COLA", tenant=ACME) -> int:
        self.n += 1
        self.recons[tenant, f"REC-{self.n}"] = {"runNumber": f"REC-{self.n}", "facilityCode": "DC-1", "sourceSystem": "ERP", "mismatched": 1,
                                                "finishedAt": z(datetime.now(timezone.utc)), "lines": [
            {"lineId": self.n, "ownerCode": "ACME", "itemCode": item, "local": 10, "external": 10 + diff, "difference": diff, "status": "MISMATCHED"},
            {"lineId": self.n + 5000, "ownerCode": "ACME", "itemCode": "SAME", "local": 1, "external": 1, "difference": 0, "status": "MATCHED"}]}
        return self.n

    # -- the peers
    def call(self, ident, peer, method, path, params, body, headers):
        self.calls.append((ident.client_id, peer, method, path))
        if peer in self.down:
            raise PeerDown(peer, f"{peer} is not reachable")
        t = ident.tenant_id
        if peer == "inventory-service":
            assert method == "GET", "ai-workers must never write to inventory"
            if path == "/api/v1/count-variances":
                rows = [v for (x, _), v in self.variances.items() if x == t and v["status"] == params["status"] and v["countedAt"] >= params["since"]]
                size, page = params["size"], params["page"]
                return {"content": rows[page * size:(page + 1) * size], "totalPages": max(1, -(-len(rows) // size))}
            if m := re.fullmatch(r"/api/v1/count-variances/(\d+)", path):
                return dict(self.variances[t, int(m[1])])
            if path == "/api/v1/reconciliations":
                return {"content": [{k: v for k, v in r.items() if k != "lines"} for (x, _), r in self.recons.items() if x == t], "totalPages": 1}
            if m := re.fullmatch(r"/api/v1/reconciliations/(\S+)", path):
                return self.recons[t, m[1]]
            if m := re.fullmatch(r"/api/v1/count-plans/(\S+)", path):
                return {"status": self.plans[m[1]]}
            if path == "/api/v1/stock-balances":
                return {"content": [{"locationCode": "A-01"}, {"locationCode": "B-02"}, {"locationCode": "A-01"}]}
        if method == "POST":
            if self.paused:
                raise PeerRefused(peer, 409, "AGENT_PAUSED", "Kai is paused")
            key = headers["Idempotency-Key"]
            if key in self.keys:
                rid, task = self.keys[key]
                assert task == body["task"], "the same key must carry the same task"
                return {"runId": rid, "status": self.runs[rid]["status"]}
            rid = str(uuid.uuid4())
            self.keys[key] = (rid, body["task"])
            self.runs[rid] = {"tenant": t, "task": body["task"], "corr": headers["X-Correlation-Id"], "status": "QUEUED", "events": [], "approvalWaits": [], "inputTokens": 900,
                              "outputTokens": 100, "errorCode": None, "errorMessage": None, "final": False, "endedAt": None}
            if self.lose_answer:
                self.lose_answer = False
                raise PeerDown(peer, "agent-runtime did not answer in time", sent=True)
            return {"runId": rid, "status": "QUEUED"}
        r = self.runs[path.rsplit("/", 1)[1]]
        assert r["tenant"] == t
        return json.loads(json.dumps(r))

    # -- Kai works
    def event(self, r, kind, **detail):
        r["events"].append({"seq": len(r["events"]) + 1, "kind": kind, "title": kind, "detail": detail, "at": z(datetime.now(timezone.utc))})

    def end(self, r, status="COMPLETED", answer="Report.", code=None):
        if answer and status == "COMPLETED":
            self.event(r, "FINAL", text=answer)
        r.update(status=status, final=True, endedAt=z(datetime.now(timezone.utc)), errorCode=code, errorMessage="it broke" if code else None)

    def last(self) -> dict:
        return list(self.runs.values())[-1]

    def propose(self, tool="propose_variance_decision", args=None) -> dict:
        r = self.last()
        look = {"variance_id": 1}
        self.event(r, "TOOL_CALL", tool="get_count_variance", input=look)
        self.event(r, "TOOL_RESULT", tool="get_count_variance", text='{"variance": -5}', isError=False)
        self.event(r, "TOOL_CALL", tool=tool, input={**(args or {"variance_id": 1, "decision": "ACCEPT"}), "rationale": "A small difference, seen twice."})
        self.event(r, "TOOL_RESULT", tool=tool, text="{}", isError=False)
        pid, aid = str(uuid.uuid4()), str(uuid.uuid4())
        self.event(r, "PROPOSAL", proposalId=pid, approvalId=aid, summary="Accept the count", commandType="inventory.variance.decide", targetService="inventory-service",
                   expiresAt=z(datetime.now(timezone.utc) + timedelta(days=3)), inboxUrl="http://localhost:7118/ui/requests/" + aid)
        r["status"] = "WAITING_APPROVAL"
        r["approvalWaits"].append({"proposalId": pid, "approvalId": aid, "decision": None, "decidedBy": None, "decidedAt": None, "resultRef": None, "note": None})
        return r

    def decide(self, decision, ref=None, by="acme.supervisor", note=None):
        self.last()["approvalWaits"][-1].update(decision=decision, decidedBy=by, decidedAt=z(datetime.now(timezone.utc)), resultRef=ref, note=note)


class FakeVerifier:
    def decode(self, token, audience):
        name = token[4:]
        if not token.startswith("tok:") or name not in PEOPLE:
            raise AuthError(401, "INVALID_TOKEN", "not valid")
        roles, tenant = PEOPLE[name]
        return {"sub": name, "preferred_username": name, "name": name, "iss": "test", "azp": "web", "exp": int(time.time()) + 3600, "roles": roles,
                **({"tenant_id": tenant} if tenant else {})}

    def actor(self, token):
        return Actor.from_claims(self.decode(token, None))


@pytest.fixture(scope="module")
def app():
    settings = dataclasses.replace(load_settings(), db_names={"inventory": TEST_DB})
    if not settings.db_password:
        pytest.skip("no local MySQL credentials")
    admin = Database(settings, "information_schema")
    with admin.tx() as cur:
        cur.execute(f"DROP DATABASE IF EXISTS `{TEST_DB}`")
    ctx = Context(settings, [Kai()], FakeVerifier(), World(settings))
    db = ctx.first.db
    db.create_database_if_missing()
    migrate(db, "inventory", True)
    flask = create_flask(ctx)
    flask.testing = True
    yield {"app": flask, "ctx": ctx, "db": db, "engine": ctx.first.engine, "world": ctx.peers}
    db.close()
    with admin.tx() as cur:
        cur.execute(f"DROP DATABASE IF EXISTS `{TEST_DB}`")
    admin.close()


@pytest.fixture
def w(app):
    """A clean start for each test: the cases of earlier tests are finished, the settings are the defaults."""
    app["world"].reset()
    with app["db"].tx() as cur:
        cur.execute("UPDATE agent_case SET case_status='CLOSED', open_key=NULL, next_check_at=NULL")
        cur.execute("UPDATE analysis_run SET started_at=started_at - INTERVAL 3 DAY, completed_at=NULL")
        cur.execute("DELETE FROM agent_objective WHERE id NOT IN (SELECT objective_id FROM agent_case)")
        cur.execute("UPDATE agent_objective SET automatic=0, interval_minutes=30, daily_task_limit=10, min_units=1, watch_from=UTC_TIMESTAMP(6) - INTERVAL 1 HOUR, next_look_at=NULL")
    app["engine"].objective(ACME)
    with app["db"].tx() as cur:
        cur.execute("UPDATE agent_objective SET watch_from=UTC_TIMESTAMP(6) - INTERVAL 1 HOUR")
    return app


def api(a, method, path, who, body=None, headers=None):
    return a["app"].test_client().open(path, method=method, json=body, headers={**(headers or {}), **({"Authorization": "Bearer tok:" + who} if who else {})})


def look(a, who="acme.inventory"):
    r = api(a, "POST", K + "/look", who)
    assert r.status_code == 200, r.json
    return r.json["opened"]


def go(a, passes=1):
    """Let time pass: every waiting case is due, then one pass of the engine."""
    for _ in range(passes):
        with a["db"].tx() as cur:
            cur.execute("UPDATE agent_case SET next_check_at=UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE next_check_at IS NOT NULL")
        a["engine"].run_once()


def case(a, cid, who="acme.inventory"):
    r = api(a, "GET", f"{K}/cases/{cid}", who)
    assert r.status_code == 200, r.json
    return r.json


def started(a):
    vid = a["world"].variance()
    [cid] = look(a)
    go(a)
    assert case(a, cid)["status"] == "AI_WORKING"
    return vid, cid


# ------------------------------------------------------------------------------------------------ from finding to stock

def test_a_difference_goes_from_finding_to_corrected_stock(w):
    world = w["world"]
    vid, cid = started(w)
    assert world.last()["corr"] == cid and str(vid) in world.last()["task"] and "simulate:" not in world.last()["task"]
    world.propose()
    go(w)
    c = case(w, cid)
    assert c["status"] == "WAITING_DECISION" and c["advice"] == "ACCEPT" and "approval inbox" in c["waitingFor"]
    a = c["attemptList"][0]
    assert [e["tool"] for e in a["evidence"]] == ["get_count_variance", "propose_variance_decision"] and a["evidence"][0]["question"] == {"variance_id": 1}
    assert a["proposals"][0]["rationale"] == "A small difference, seen twice."
    world.decide("EXECUTED", "adjustment request ADJ-1 (PENDING_APPROVAL)")
    world.variances[ACME, vid].update(status="ACCEPTED", adjustmentNumber="ADJ-1", adjustmentStatus="PENDING_APPROVAL")
    world.end(world.last())
    go(w)
    c = case(w, cid)
    assert c["status"] == "CARRYING_OUT" and "second person" in c["waitingFor"] and c["result"] is None      # not done while stock is unchanged
    go(w, 2)
    world.variances[ACME, vid]["adjustmentStatus"] = "APPROVED"
    go(w)
    c = case(w, cid)
    assert c["status"] == "CLOSED" and c["result"]["code"] == "STOCK_CORRECTED" and "-5 EA" in c["result"]["text"] and c["attemptList"][0]["answer"] == "Report."
    assert [h["to"] for h in c["history"]] == ["OPEN", "AI_WORKING", "WAITING_DECISION", "CARRYING_OUT", "CLOSED"]
    assert c["attemptList"][0]["proposals"][0]["resultUrl"].endswith("/ui/adjustments/ADJ-1")
    events = [json.loads(r["payload"]) for r in w["db"].all("SELECT payload FROM outbox_event WHERE correlation_id=%s ORDER BY occurred_at", (cid,))]
    assert [e["eventType"] for e in events] == ["AiCaseOpened", "AiCaseGivenToEmployee", "AiCaseClosed"]
    assert len(world.runs) == 1


@pytest.mark.parametrize("decision,ref,variance,plan,code", [
    ("EXECUTED", "adjustment request ADJ-2 (PENDING_APPROVAL)", {"status": "ACCEPTED", "adjustmentNumber": "ADJ-2", "adjustmentStatus": "REJECTED"}, None, "CORRECTION_REJECTED"),
    ("EXECUTED", "recount of A-01 in count CNT-7", {"status": "REJECTED"}, None, "RECOUNT_ORDERED"),
    ("EXECUTED", "count CNT-NEW (PLANNED)", {}, "CLOSED", "COUNT_DONE"),
    ("EXECUTED", "count CNT-NEW (PLANNED)", {}, "CANCELLED", "COUNT_CANCELLED"),
    ("REJECTED", None, {}, None, "ADVICE_REJECTED"),
])
def test_every_other_way_a_case_ends(w, decision, ref, variance, plan, code):
    vid, cid = started(w)
    w["world"].propose()
    go(w)
    if plan:
        w["world"].plans["CNT-NEW"] = "PLANNED"
    w["world"].decide(decision, ref, note="Not now" if decision == "REJECTED" else None)
    w["world"].variances[ACME, vid].update(variance)
    w["world"].end(w["world"].last())
    go(w)
    if plan:
        assert case(w, cid)["waitingFor"] == "Count CNT-NEW is planned: a supervisor releases it"
        w["world"].plans["CNT-NEW"] = plan
        go(w)
    c = case(w, cid)
    assert (c["status"], c["result"]["code"]) == ("CLOSED", code)
    if decision == "REJECTED":
        assert "Not now" in c["result"]["text"]


# ------------------------------------------------------------------------------------------------ never twice

def test_the_same_difference_never_opens_two_cases(w):
    w["world"].variance()
    [cid] = look(w)
    assert look(w) == [] and look(w, "acme.governor") == []
    with w["db"].tx() as cur:                       # even after it was closed
        cur.execute("UPDATE agent_case SET case_status='CLOSED' WHERE case_uuid=%s", (uuid.UUID(cid).bytes,))
    assert look(w) == []


def test_another_system_that_keeps_disagreeing_stays_one_case_until_it_is_closed(w):
    first = w["world"].recon()
    [cid] = look(w)
    second = w["world"].recon()
    assert look(w) == [] and case(w, cid)["alsoSeen"] == 1
    go(w)
    assert "propose_stock_count" in w["world"].last()["task"] and "Do not propose an adjustment" in w["world"].last()["task"]
    with w["db"].tx() as cur:
        cur.execute("UPDATE agent_case SET case_status='CLOSED', open_key=NULL WHERE case_uuid=%s", (uuid.UUID(cid).bytes,))
    assert look(w) == []                             # the two lines seen so far belong to the closed case
    third = w["world"].recon()
    assert len(look(w)) == 1 and len({first, second, third}) == 3


def test_a_lost_answer_does_not_start_a_second_run(w):
    w["world"].variance()
    [cid] = look(w)
    w["world"].lose_answer = True
    go(w)
    assert case(w, cid)["status"] == "OPEN" and "did not answer in time" in case(w, cid)["waitingFor"] and len(w["world"].runs) == 1
    go(w)
    c = case(w, cid)
    assert c["status"] == "AI_WORKING" and len(w["world"].runs) == 1 and c["attempts"] == 1


def test_two_instances_do_not_work_on_one_case(w):
    from ai_workers.engine import Engine
    w["world"].variance()
    [cid] = look(w)
    other = Engine(w["engine"].worker, w["db"], w["world"])
    row = w["db"].one("SELECT id FROM agent_case WHERE case_uuid=%s", (uuid.UUID(cid).bytes,))
    t = {"tenant_id": ACME, "tenant_code": "ACME"}
    assert [w["engine"].step(t, row["id"]), other.step(t, row["id"])] == [True, False]
    assert len(w["world"].runs) == 1


# ------------------------------------------------------------------------------------------------ nothing is lost

def test_stopped_services_and_a_paused_kai_only_delay_a_case(w):
    world = w["world"]
    world.down = {"inventory-service"}
    r = api(w, "POST", K + "/look", "acme.inventory")
    assert r.status_code == 503 and r.json["errorCode"] == "SOURCE_UNAVAILABLE"
    world.down = set()
    vid = world.variance()
    [cid] = look(w)
    world.down = {"agent-runtime"}
    go(w, 3)
    assert case(w, cid)["status"] == "OPEN" and "agent-runtime is not reachable" in case(w, cid)["waitingFor"]
    world.down, world.paused = set(), True
    go(w, 3)
    assert case(w, cid)["status"] == "OPEN" and "Kai is paused" in case(w, cid)["waitingFor"]
    world.paused = False
    go(w)
    assert case(w, cid)["status"] == "AI_WORKING" and case(w, cid)["attempts"] == 1
    world.propose()
    world.decide("EXECUTED", "adjustment request ADJ-9 (PENDING_APPROVAL)")
    world.variances[ACME, vid].update(status="ACCEPTED", adjustmentNumber="ADJ-9", adjustmentStatus="APPROVED")
    world.end(world.last())
    world.down = {"inventory-service"}
    go(w, 2)
    assert case(w, cid)["status"] == "AI_WORKING"
    world.down = set()
    go(w)
    assert case(w, cid)["result"]["code"] == "STOCK_CORRECTED"


def test_a_used_up_budget_waits_and_failed_runs_end_with_a_person(w):
    world = w["world"]
    _, cid = started(w)
    for _ in range(4):
        world.end(world.last(), "FAILED", None, "BUDGET_EXHAUSTED")
        go(w)
        assert case(w, cid)["status"] == "OPEN" and "budget" in case(w, cid)["waitingFor"]
        go(w)
    for n in range(3):
        assert case(w, cid)["status"] == "AI_WORKING"
        world.end(world.last(), "FAILED", None, "LLM_ERROR")
        go(w, 1 if n == 2 else 2)
    c = case(w, cid)
    assert c["status"] == "NEEDS_ATTENTION" and "failed 3 times" in c["waitingFor"] and len(world.runs) == 7
    go(w, 3)
    assert len(world.runs) == 7
    assert api(w, "POST", f"{K}/cases/{cid}/ask-again", "acme.inventory").status_code == 200
    go(w)
    assert case(w, cid)["status"] == "AI_WORKING" and case(w, cid)["attemptList"][0]["askedBy"] == "acme.inventory"


def test_look_now_tries_waiting_cases_at_once(w):
    world = w["world"]
    _, cid = started(w)
    world.end(world.last(), "FAILED", None, "BUDGET_EXHAUSTED")
    go(w)
    w["engine"].run_once()
    assert case(w, cid)["status"] == "OPEN" and len(world.runs) == 1          # it would wait an hour
    assert look(w) == []
    w["engine"].run_once()
    assert case(w, cid)["status"] == "AI_WORKING" and len(world.runs) == 2


def test_no_proposal_asks_a_person_who_can_close_it(w):
    _, cid = started(w)
    w["world"].end(w["world"].last(), answer="Please check the label.")
    go(w)
    c = case(w, cid)
    assert c["status"] == "NEEDS_ATTENTION" and c["attemptList"][0]["answer"] == "Please check the label."
    assert api(w, "POST", f"{K}/cases/{cid}/close", "acme.inventory", {"note": "ok"}).status_code == 400
    r = api(w, "POST", f"{K}/cases/{cid}/close", "acme.inventory", {"note": "The label was wrong"})
    assert r.json["result"] == {**r.json["result"], "code": "HANDLED_BY_PERSON", "by": "acme.inventory", "text": "The label was wrong"}
    assert api(w, "POST", f"{K}/cases/{cid}/close", "acme.inventory", {"note": "And again"}).json["errorCode"] == "CASE_STATE"


def test_a_person_who_decides_in_inventory_is_followed_too(w):
    vid = w["world"].variance()
    [cid] = look(w)
    w["world"].variances[ACME, vid].update(status="ACCEPTED", adjustmentNumber="ADJ-5", adjustmentStatus="PENDING_APPROVAL")
    go(w)
    assert case(w, cid)["status"] == "CARRYING_OUT" and w["world"].runs == {}       # no money spent on a decided case
    w["world"].variances[ACME, vid]["adjustmentStatus"] = "APPROVED"
    go(w)
    assert case(w, cid)["result"]["code"] == "STOCK_CORRECTED" and "without the AI's advice" in case(w, cid)["result"]["text"]


def test_a_decision_in_inventory_while_the_proposal_waits(w):
    vid, cid = started(w)
    w["world"].propose()
    go(w)
    w["world"].variances[ACME, vid].update(status="REJECTED")
    go(w)
    assert case(w, cid)["status"] == "WAITING_DECISION"                              # the inbox's answer may only be late
    with w["db"].tx() as cur:
        cur.execute("UPDATE agent_case SET facts=JSON_SET(facts, '$._handledSeenAt', '2020-01-01T00:00:00') WHERE case_uuid=%s", (uuid.UUID(cid).bytes,))
    go(w)
    c = case(w, cid)
    assert c["result"]["code"] == "RECOUNT_ORDERED" and "reject it there" in c["result"]["text"] and "_handledSeenAt" not in c["facts"]


def test_an_expired_proposal_needs_attention(w):
    _, cid = started(w)
    w["world"].propose()
    w["world"].decide("EXPIRED", by=None)
    w["world"].end(w["world"].last())
    go(w)
    assert case(w, cid)["status"] == "NEEDS_ATTENTION" and "expired" in case(w, cid)["waitingFor"]


# ------------------------------------------------------------------------------------------------ what it watches

def test_the_daily_limit_and_the_largest_first(w):
    for d in (-3, 40, -900):
        w["world"].variance(d, system=1000)
    assert len(look(w)) == 3
    assert api(w, "PUT", K + "/settings", "acme.governor", {"dailyTaskLimit": 1}).status_code == 200
    go(w, 2)
    rows = api(w, "GET", K + "/cases?status=ALL_OPEN", "acme.inventory").json["content"]
    assert [r["units"] for r in rows] == [900, 40, 3] and [r["status"] for r in rows] == ["AI_WORKING", "OPEN", "OPEN"]
    assert "the most you allow" in rows[1]["waitingFor"] and len(w["world"].runs) == 1


def test_small_and_old_differences_are_left_alone(w):
    w["world"].variance(-2)
    w["world"].variance(-50, countedAt=z(datetime.now(timezone.utc) - timedelta(days=2)))
    w["world"].variance(0)
    api(w, "PUT", K + "/settings", "acme.governor", {"minUnits": 3})
    assert look(w) == []
    api(w, "PUT", K + "/settings", "acme.governor", {"watchFrom": z(datetime.now(timezone.utc) - timedelta(days=3))})
    assert len(look(w)) == 1


def test_the_automatic_check_is_off_until_a_governor_turns_it_on(w):
    w["world"].variance()
    go(w)
    assert w["world"].runs == {} and w["world"].calls == []
    api(w, "PUT", K + "/settings", "acme.governor", {"automatic": True, "intervalMinutes": 5})
    w["engine"].run_once()
    assert len(w["world"].runs) == 1
    w["world"].variance()
    w["engine"].run_once()
    assert len(w["world"].runs) == 1                                                # not again before five minutes


def test_settings_are_checked(w):
    v = api(w, "GET", K, "acme.governor").json["settings"]["version"]
    r = api(w, "PUT", K + "/settings", "acme.governor", {"intervalMinutes": 1, "dailyTaskLimit": True, "minUnits": "NaN", "watchFrom": "2999-01-01", "automatic": "yes", "x": 1})
    assert r.status_code == 400 and {x["field"] for x in r.json["violations"]} == {"intervalMinutes", "dailyTaskLimit", "minUnits", "watchFrom", "automatic", "x"}
    assert api(w, "PUT", K + "/settings", "acme.governor", {"minUnits": 2, "version": v}).status_code == 200
    assert api(w, "PUT", K + "/settings", "acme.governor", {"minUnits": 3, "version": v}).json["errorCode"] == "VERSION_CONFLICT"


def test_simulated_mode_adds_the_stand_ins_instruction_and_live_mode_never_does(w):
    w["world"].mode = "SIMULATED"
    w["world"].variance(-5)
    w["world"].variance(-60)
    w["world"].variance(-60, planStatus="CLOSED", canRecount=False, canAccept=False)
    w["world"].recon()
    look(w)
    go(w)
    text = "\n".join(r["task"] for r in w["world"].runs.values())
    assert text.count("simulate:tool get_count_variance") == 3
    assert text.count('"decision": "ACCEPT"') == 1 and text.count('"decision": "RECOUNT"') == 1 and text.count("simulate:tool propose_stock_count") == 2
    assert '"locations": ["A-01", "B-02"]' in text


# ------------------------------------------------------------------------------------------------ who may do what

def test_tenants_and_roles(w):
    w["world"].variance(tenant=GLOBEX)
    w["world"].variance()
    [mine] = look(w)
    assert {c[0] for c in w["world"].calls} == {"scm-ai-workers-acme"}
    for who, status in (("globex.admin", 404), ("acme.viewer", 403), ("acme.associate", 403), ("acme.kai", 403), (None, 401), ("nobody", 401), ("acme.auditor", 200)):
        assert api(w, "GET", f"{K}/cases/{mine}", who).status_code == status, who
    assert api(w, "GET", K + "/cases", "globex.admin").json["totalElements"] == 0
    assert api(w, "GET", K + "/cases", "globex.admin", headers={"X-Tenant-Id": ACME}).json["errorCode"] == "TENANT_MISMATCH"
    assert api(w, "GET", f"{K}/cases/{mine}", "platform.support", headers={"X-Tenant-Id": ACME}).status_code == 200
    assert api(w, "GET", K + "/cases", "platform.support").json["errorCode"] == "TENANT_REQUIRED"
    for who in ("acme.auditor", "platform.support", "platform.admin"):
        h = {"X-Tenant-Id": ACME} if who.startswith("platform") else None
        assert api(w, "POST", K + "/look", who, headers=h).status_code == 403, who
        assert api(w, "POST", f"{K}/cases/{mine}/close", who, {"note": "Not allowed"}, h).status_code == 403, who
    assert api(w, "PUT", K + "/settings", "acme.inventory", {"minUnits": 0}).status_code == 403
    assert api(w, "GET", "/api/v1/workers/nobody/cases", "acme.inventory").status_code == 404
    assert api(w, "GET", K + "/cases?status=WRONG", "acme.inventory").status_code == 400
    assert api(w, "GET", K + "/cases/not-a-case", "acme.inventory").status_code == 404


def test_the_record_cannot_be_rewritten(w):
    _, cid = started(w)
    for table in ("case_history", "case_observation"):
        with pytest.raises(Exception, match="append-only"):
            with w["db"].tx() as cur:
                cur.execute(f"UPDATE {table} SET created_by='x'")
        with pytest.raises(Exception, match="append-only"):
            with w["db"].tx() as cur:
                cur.execute(f"DELETE FROM {table}")


# ------------------------------------------------------------------------------------------------ pages

def browser(a, who):
    sid, csrf = secrets.token_urlsafe(16), secrets.token_urlsafe(16)
    ui.SESSIONS[sid] = {"seen": time.time(), "csrf": csrf, "tenant": None, "flash": None, "claims": FakeVerifier().decode("tok:" + who, None),
                        "exp": int(time.time()) + 3600, "access_token": "tok:" + who, "id_token": "id"}
    c = a["app"].test_client()
    with c.session_transaction() as s:
        s["sid"] = sid
    return c, csrf


def test_pages_for_every_state_of_a_case(w):
    world = w["world"]
    c, csrf = browser(w, "acme.inventory")
    vid = world.variance()
    world.recon()
    r = c.post("/ui/look", data={"_csrf": csrf}, follow_redirects=True)
    assert r.status_code == 200 and "2 new cases" in r.text
    cid = next(x["caseId"] for x in api(w, "GET", K + "/cases?type=COUNT_DIFFERENCE&status=OPEN", "acme.inventory").json["content"])

    def shows(*texts):
        r = c.get("/ui/cases/" + cid)
        assert r.status_code == 200, r.text
        for t in texts:
            assert t in r.text, t
        return r.text

    shows("Kai has not been asked yet", 'http-equiv="refresh"')
    go(w)
    shows("Kai is working")
    for p in ("/ui/dashboard", "/ui/cases", "/ui/cases?q=DC-1&type=SYSTEM_MISMATCH", "/ui/watch", "/ui/guide", "/ui/me", "/"):
        assert c.get(p).status_code == 200, p
    run = next(r for r in world.runs.values() if "Count difference" in r["task"])
    world.runs = {k: v for k, v in world.runs.items() if v is not run} | {k: v for k, v in world.runs.items() if v is run}
    world.propose()
    go(w)
    shows("Decide in the approval inbox", "A small difference, seen twice.", 'http-equiv="refresh"')
    world.decide("EXECUTED", "adjustment request ADJ-1 (PENDING_APPROVAL)")
    world.variances[ACME, vid].update(status="ACCEPTED", adjustmentNumber="ADJ-1", adjustmentStatus="PENDING_APPROVAL")
    world.end(run)
    go(w)
    shows("waits for a second person", "/ui/adjustments/ADJ-1")
    world.variances[ACME, vid]["adjustmentStatus"] = "APPROVED"
    go(w)
    assert 'http-equiv="refresh"' not in shows("Stock corrected")                     # a closed case stands still
    assert c.get("/ui/tenants").status_code == 403 and c.get("/ui/cases/nope").status_code == 404
    s, _ = browser(w, "platform.support")
    assert s.get("/ui/tenants").status_code == 200 and s.get("/ui/dashboard").status_code == 200


def test_page_forms(w):
    g, csrf = browser(w, "acme.governor")
    page = g.get("/ui/watch").text
    before = re.search(r'name="watchFromBefore" value="([^"]*)"', page)[1]
    form = {"_csrf": csrf, "version": re.search(r'name="version" value="(\d+)"', page)[1], "watchFromBefore": before, "watchFrom": before, "automatic": "true",
            "intervalMinutes": "15", "dailyTaskLimit": "4", "minUnits": "2.5"}
    old = api(w, "GET", K, "acme.governor").json["settings"]["watchFrom"]
    assert "Saved." in g.post("/ui/watch", data=form, follow_redirects=True).text
    s = api(w, "GET", K, "acme.governor").json["settings"]
    assert (s["automatic"], s["intervalMinutes"], s["dailyTaskLimit"], s["minUnits"], s["watchFrom"]) == (True, 15, 4, 2.5, old)
    assert "VERSION_CONFLICT" in g.post("/ui/watch", data=form, headers={"Referer": "http://localhost/ui/watch"}, follow_redirects=True).text
    assert "intervalMinutes" in g.post("/ui/watch", data={**form, "intervalMinutes": "abc"}, headers={"Referer": "http://localhost/ui/watch"}, follow_redirects=True).text
    i, icsrf = browser(w, "acme.inventory")
    assert "FORBIDDEN" in i.post("/ui/watch", data={**form, "_csrf": icsrf}, headers={"Referer": "http://localhost/ui/watch"}, follow_redirects=True).text
    assert i.post("/ui/look", data={"_csrf": "wrong"}).status_code == 403


def test_sign_out_works_also_from_an_old_page(w):
    c, csrf = browser(w, "acme.inventory")
    r = c.post("/logout", data={"_csrf": csrf})
    assert r.status_code == 302 and "/protocol/openid-connect/logout" in r.location and "id_token_hint" in r.location
    assert c.post("/logout", data={"_csrf": csrf}).status_code == 302
    r = c.post("/ui/look", data={"_csrf": csrf})
    assert r.status_code == 403 and "out of date" in r.text
    assert c.get("/ui/cases").status_code == 302
