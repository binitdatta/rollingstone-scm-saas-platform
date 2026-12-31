"""Quinn, the AI wave planner, against a MySQL test schema of its own, with stand-ins for the warehouse and agent-runtime."""
from __future__ import annotations

import dataclasses
import re
from datetime import datetime, timedelta, timezone

import pytest

from ai_workers.config import load_settings
from ai_workers.db import Database
from ai_workers.kai import Kai
from ai_workers.main import Context, create_flask
from ai_workers.migrations import migrate
from ai_workers.morgan import Morgan
from ai_workers.quinn import Quinn
from ai_workers.riley import Riley

import test_ai_workers as base
from test_ai_workers import ACME, GLOBEX, PEOPLE, FakeVerifier, World, api

Q = "/api/v1/workers/wave-planner"
WH = "warehouse-outbound-service"
DBS = {"inventory": "scm_ai_inventory_pytest4_db", "procurement": "scm_ai_procurement_pytest4_db", "fulfillment": "scm_ai_fulfillment_pytest4_db", "wave": "scm_ai_wave_pytest_db"}
PEOPLE.update({"acme.supervisor": (["warehouse-supervisor"], ACME), "acme.orders": (["order-manager"], ACME)})


def at(hours=0):
    return (datetime.now(timezone.utc) + timedelta(hours=hours)).isoformat().replace("+00:00", "Z")


class Floor(World):
    """Waiting orders per facility and waves, in memory."""

    def reset(self):
        super().reset()
        self.orders: dict[str, dict] = {}
        self.waves: dict[str, dict] = {}
        self.refuse: set[str] = set()
        self.seq = getattr(self, "seq", 0)

    def order(self, number, facility="DC-1", tenant=ACME, priority=50, ship_by=None, blocked=None, received=None):
        self.seq += 1
        self.orders[number] = {"id": self.seq, "tenant": tenant, "facility": facility, "outboundNumber": number, "orderNumber": "SO-" + number, "customerCode": "CUST-1", "channelCode": None,
                               "serviceLevel": "STANDARD", "priority": priority, "shipBy": ship_by, "receivedAt": received or at(), "lines": 1, "units": 12, "blocked": blocked}

    def wave(self, number, status, **counts):
        self.waves[number] = {"waveNumber": number, "status": status, "orderCounts": {"PLANNED": 0, "RELEASED": 0, "REFUSED": 0, "REMOVED": 0, **counts}}

    def call(self, ident, peer, method, path, params, body, headers):
        t, params = ident.tenant_id, params or {}
        if peer != WH:
            return super().call(ident, peer, method, path, params, body, headers)
        assert method == "GET", "ai-workers must never write to this service"
        assert ident.client_id.startswith("scm-ai-workers-wave-")
        if peer in self.down:
            raise base.PeerDown(peer, f"{peer} is not reachable")
        mine = [o for o in self.orders.values() if o["tenant"] == t]
        if path == "/api/v1/waves/waiting":
            return [{"facilityCode": f, "waiting": sum(o["facility"] == f for o in mine)} for f in sorted({o["facility"] for o in mine})]
        if path == "/api/v1/waves/candidates":
            f = params["facility"]
            if f in self.refuse:
                raise base.PeerRefused(peer, 409, "FACILITY_UNKNOWN", "no such facility")
            rows = [{k: v for k, v in o.items() if k not in ("tenant", "facility")} for o in mine if o["facility"] == f]
            return {"facilityCode": f, "waiting": len(rows), "limits": {"maxOrders": 50, "maxOrderLines": 500}, "templates": [{"code": "AM", "fulfillmentType": "MIXED", "maxOrders": 20, "maxOrderLines": None}],
                    "pickWork": {"OPEN": 3, "ASSIGNED": 1, "IN_PROGRESS": 1}, "orders": rows}
        if m := re.fullmatch(r"/api/v1/waves/(\S+)", path):
            return self.waves[m[1]]
        raise AssertionError(path)


@pytest.fixture(scope="module")
def app():
    settings = dataclasses.replace(load_settings(), db_names=DBS)
    if not settings.db_password:
        pytest.skip("no local MySQL credentials")
    admin = Database(settings, "information_schema")

    def drop():
        with admin.tx() as cur:
            for d in DBS.values():
                cur.execute(f"DROP DATABASE IF EXISTS `{d}`")
    drop()
    ctx = Context(settings, [Kai(), Riley(), Morgan(), Quinn()], FakeVerifier(), Floor(settings))
    for x in ctx.workers.values():
        x.db.create_database_if_missing()
        migrate(x.db, x.engine.worker.key, True)
    flask = create_flask(ctx)
    flask.testing = True
    r = ctx.worker("wave-planner")
    yield {"app": flask, "ctx": ctx, "db": r.db, "engine": r.engine, "world": ctx.peers}
    for x in ctx.workers.values():
        x.db.close()
    drop()
    admin.close()


@pytest.fixture
def w(app):
    app["world"].reset()
    with app["db"].tx() as cur:
        cur.execute("UPDATE agent_case SET case_status='CLOSED', open_key=NULL, next_check_at=NULL")
        cur.execute("UPDATE analysis_run SET started_at=started_at - INTERVAL 3 DAY, completed_at=NULL")
        cur.execute("UPDATE wave_need SET open_key=NULL")
    app["engine"].objective(ACME)
    with app["db"].tx() as cur:
        cur.execute("UPDATE agent_objective SET automatic=0, daily_task_limit=10, min_units=1, next_look_at=NULL")
    return app


def look(a, who="acme.supervisor"):
    r = api(a, "POST", Q + "/look", who)
    assert r.status_code == 200, r.json
    return r.json["opened"]


go = base.go


def case(a, cid, who="acme.supervisor"):
    r = api(a, "GET", f"{Q}/cases/{cid}", who)
    assert r.status_code == 200, r.json
    return r.json


def advised(a, *numbers):
    [cid] = look(a)
    go(a)
    a["world"].propose("propose_wave", {"facility": "DC-1", "orders": list(numbers)})
    go(a)
    assert case(a, cid)["status"] == "WAITING_DECISION"
    return cid


def executed(a, ref):
    a["world"].decide("EXECUTED", ref, by="acme.supervisor")
    a["world"].end(a["world"].last())


def age(a, cid, hours):
    with a["db"].tx() as cur:
        cur.execute("UPDATE agent_case SET closed_at=closed_at - INTERVAL %s HOUR, opened_at=opened_at - INTERVAL %s HOUR WHERE case_uuid=%s", (hours, hours + 1, base.uuid.UUID(cid).bytes))


def test_waiting_orders_go_from_finding_to_a_released_wave(w):
    w["world"].order("OB-1", priority=10, ship_by=at(5))
    w["world"].order("OB-2")
    w["world"].order("OB-3", blocked="on hold: CREDIT")
    cid = advised(w, "OB-1", "OB-2")
    c = case(w, cid)
    assert c["title"] == "DC-1: 2 orders wait to be picked, 1 of them due within 24 hours"
    task = w["world"].last()["task"]
    assert "OB-1: priority 10" in task and "OB-3" not in task and "1 more cannot go now" in task and "3 open, 2 with a picker" in task
    assert "AM (MIXED) at most 20 orders and 500 lines" in task and "propose_wave" in task and "simulate:" not in task
    del w["world"].orders["OB-1"], w["world"].orders["OB-2"]
    w["world"].wave("WV-1", "RELEASED", RELEASED=1, REFUSED=1)
    executed(w, "wave WV-1 (RELEASED): 1 of 2 orders to picking, 1 refused")
    go(w)
    c = case(w, cid)
    assert c["status"] == "CLOSED" and c["result"]["code"] == "WAVE_RELEASED" and c["advice"] == "RELEASE_WAVE"
    assert "1 order went to picking" in c["result"]["text"] and "1 order could not go" in c["result"]["text"]
    assert c["attemptList"][0]["proposals"][0]["resultUrl"].endswith("/ui/waves/WV-1") and look(w) == []
    w["world"].order("OB-4")                                                   # a new order: a new case, although the old orders are gone
    [again] = look(w)
    assert again != cid


@pytest.mark.parametrize("status,counts,text", [("RELEASING", {"PLANNED": 2, "RELEASED": 1}, "stopped halfway: 2 orders"), ("CANCELLED", {"REFUSED": 3}, "No order of wave WV-9")])
def test_a_wave_that_did_not_finish_goes_to_a_person(w, status, counts, text):
    w["world"].order("OB-1")
    cid = advised(w, "OB-1")
    w["world"].wave("WV-9", status, **counts)
    executed(w, f"wave WV-9 ({status}): 1 of 3 orders to picking")
    go(w)
    c = case(w, cid)
    assert c["status"] == "NEEDS_ATTENTION" and text in c["waitingFor"]
    assert api(w, "POST", f"{Q}/cases/{cid}/ask-again", "acme.supervisor").status_code == 200


def test_orders_left_behind_are_looked_at_again_after_some_hours_or_when_due(w):
    w["world"].order("OB-1")
    w["world"].order("OB-2", ship_by=at(30))
    cid = advised(w, "OB-1")
    del w["world"].orders["OB-1"]
    w["world"].wave("WV-1", "RELEASED", RELEASED=1)
    executed(w, "wave WV-1 (RELEASED): 1 of 1 orders to picking")
    go(w)
    assert "1 order still wait" in case(w, cid)["result"]["text"] and look(w) == []
    w["world"].orders["OB-2"]["shipBy"] = at(20)
    [cid] = look(w)
    assert api(w, "POST", f"{Q}/cases/{cid}/close", "acme.supervisor", {"note": "Handled by hand"}).status_code in (200, 409)
    w["world"].orders.clear()
    go(w)
    assert case(w, cid)["status"] == "CLOSED"


def test_a_rejected_wave_stays_quiet_until_something_changes(w):
    w["world"].order("OB-1")
    cid = advised(w, "OB-1")
    w["world"].decide("REJECTED", by="acme.supervisor", note="The shift ends in ten minutes")
    w["world"].end(w["world"].last())
    go(w)
    assert case(w, cid)["result"]["code"] == "ADVICE_REJECTED" and look(w) == []
    age(w, cid, 5)
    assert look(w) == []
    age(w, cid, 20)
    [again] = look(w)
    assert again != cid


def test_orders_that_are_gone_cost_nothing(w):
    w["world"].order("OB-1")
    [cid] = look(w)
    w["world"].orders.clear()
    go(w)
    c = case(w, cid)
    assert c["result"]["code"] == "NOTHING_WAITS" and not w["world"].runs and look(w) == []


def test_what_is_not_a_case(w):
    w["world"].order("OB-1", tenant=GLOBEX)
    w["world"].order("OB-2", blocked="in wave WV-1")
    w["world"].order("OB-3", facility="DC-OLD", received="2020-01-01T00:00:00Z")
    w["world"].order("OB-4", facility="DC-BAD")
    w["world"].refuse.add("DC-BAD")                                            # one warehouse that cannot be read
    assert look(w) == []
    w["world"].order("OB-5", facility="DC-2")                                  # does not hide the next one
    assert len(look(w)) == 1


def test_the_fewest_orders_setting_holds(w):
    with w["db"].tx() as cur:
        cur.execute("UPDATE agent_objective SET min_units=3")
    w["world"].order("OB-1")
    w["world"].order("OB-2")
    assert look(w) == []
    w["world"].order("OB-3")
    assert len(look(w)) == 1


def test_one_case_per_warehouse_and_the_due_one_first(w):
    for i in range(3):
        w["world"].order(f"OB-A{i}")
    w["world"].order("OB-B", facility="DC-2", ship_by=at(-2))
    a, b = look(w)
    assert case(w, a)["title"].startswith("DC-2: 1 order wait") and case(w, b)["title"].startswith("DC-1: 3 orders") and look(w) == []


def test_the_stand_in_plans_every_free_order(w):
    w["world"].mode = "SIMULATED"
    w["world"].order("OB-1")
    w["world"].order("OB-2", blocked="on hold: QA")
    look(w)
    go(w)
    assert 'simulate:tool propose_wave {"facility": "DC-1", "orders": ["OB-1"]' in w["world"].last()["task"]


def test_the_stand_in_takes_only_the_urgent_orders_when_there_are_any(w):
    w["world"].mode = "SIMULATED"
    w["world"].order("OB-1")
    w["world"].order("OB-2", priority=10)
    w["world"].order("OB-3", ship_by=at(4))
    look(w)
    go(w)
    assert '"orders": ["OB-2", "OB-3"]' in w["world"].last()["task"]


@pytest.mark.parametrize("peer", [WH, "agent-runtime"])
def test_a_stopped_service_loses_no_case(w, peer):
    w["world"].order("OB-1")
    if peer == WH:
        w["world"].down.add(peer)
        assert api(w, "POST", Q + "/look", "acme.supervisor").status_code == 503
        w["world"].down.clear()
    [cid] = look(w)
    w["world"].down.add(peer)
    go(w, 2)
    assert case(w, cid)["status"] == "OPEN" and not w["world"].runs
    w["world"].down.clear()
    go(w)
    assert case(w, cid)["status"] == "AI_WORKING" and len(w["world"].runs) == 1


def test_a_stop_between_need_and_case_loses_nothing(w):
    w["world"].order("OB-1")
    with w["db"].tx() as cur:
        cur.execute("INSERT INTO wave_need (tenant_id, facility_code, open_key, order_count, found_at, created_by, updated_by) VALUES (%s,'DC-1','DC-1',1,UTC_TIMESTAMP(6),'t','t')", (ACME,))
    assert len(look(w)) == 1 and look(w) == []


def test_who_sees_quinn(w):
    assert [x["worker"] for x in api(w, "GET", "/api/v1/me", "acme.supervisor").json["workers"]] == ["inventory-controller", "wave-planner"]
    assert api(w, "GET", Q + "/cases", "acme.orders").status_code == 403


def test_the_pages_show_the_warehouse(w):
    w["world"].order("OB-1", ship_by=at(3))
    w["world"].order("OB-2", blocked="on hold: QA")
    [cid] = look(w)
    page, _ = base.browser(w, "acme.supervisor")
    html = page.get(f"/ui/cases/{cid}").get_data(as_text=True)
    assert "1 order</strong>" in html and "(OB-1)" in html and "on hold or already in a wave" in html and "/ui/waves/plan?facility=DC-1" in html
    for path, text in (("/ui/dashboard?worker=wave-planner", "Quinn"), ("/ui/watch?worker=wave-planner", "Fewest waiting orders"), ("/ui/cases?worker=wave-planner&status=ALL_OPEN", "DC-1: 1 order"),
                       ("/ui/guide?worker=wave-planner", "How waiting orders go to picking together")):
        html = page.get(path).get_data(as_text=True)
        assert text in html and "Reorder levels" not in html and "Warehouse: waves" in html
