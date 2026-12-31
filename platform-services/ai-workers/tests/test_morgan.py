"""Morgan, the AI order desk clerk, against a MySQL test schema of its own, with stand-ins for orders, stock, deliveries and agent-runtime."""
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
from ai_workers.riley import Riley

import test_ai_workers as base
from test_ai_workers import ACME, GLOBEX, PEOPLE, FakeVerifier, World, api

M = "/api/v1/workers/order-desk"
DBS = {"inventory": "scm_ai_inventory_pytest3_db", "procurement": "scm_ai_procurement_pytest3_db", "fulfillment": "scm_ai_fulfillment_pytest_db"}
PEOPLE.update({"acme.orders": (["order-manager"], ACME), "acme.service": (["customer-service-agent"], ACME), "acme.buyer": (["procurement-buyer"], ACME)})
SOON = (datetime.now(timezone.utc) + timedelta(days=5)).date().isoformat()


class Desk(World):
    """Orders, stock per warehouse and expected deliveries, in memory."""

    def reset(self):
        super().reset()
        self.orders: dict[str, dict] = {}
        self.stock: dict[tuple, int] = {}
        self.due: list[dict] = []
        self.seq = getattr(self, "seq", 0)

    def order(self, number="SO-1", short=24, reserved=0, item="COLA", tenant=ACME, hold=None):
        self.seq += 1
        self.orders[number] = {"tenant": tenant, "status": "BACKORDERED", "short": short, "reserved": reserved, "released": 0, "item": item, "hold": hold,
                               "bo": self.seq, "expected": None, "pending": 0, "failed": 0, "at": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")}
        return self.orders[number]

    def call(self, ident, peer, method, path, params, body, headers):
        t, params = ident.tenant_id, params or {}
        if peer not in ("order-management-service", "purchase-order-service", "inventory-service"):
            return super().call(ident, peer, method, path, params, body, headers)
        assert method == "GET", "ai-workers must never write to these services"
        assert ident.client_id.startswith("scm-ai-workers-fulfillment-")
        if peer in self.down:
            raise base.PeerDown(peer, f"{peer} is not reachable")
        if path == "/api/v1/backorders":
            rows = [{"id": o["bo"], "orderNumber": n, "createdAt": o["at"]} for n, o in self.orders.items() if o["tenant"] == t and o["short"]]
            return {"content": sorted(rows, key=lambda r: -r["id"]), "totalPages": 1}
        if path == "/api/v1/availability/by-facility":
            assert params["owner"] == "LE-1"
            return {"facilities": [{"facilityCode": f, "onHand": q, "allocatable": q} for (i, f), q in self.stock.items() if i == params["item"]]}
        if path == "/api/v1/expected-receipts":
            return {"content": [d for d in self.due if d["itemCode"] == params["item"]]}
        if m := re.fullmatch(r"/api/v1/orders/(\S+)", path):
            o = self.orders[m[1]]
            assert o["tenant"] == t
            bo = [{"id": o["bo"], "groupNumber": 1, "quantity": o["short"], "status": "OPEN", "expectedSupplyAt": o["expected"]}] if o["short"] else []
            return {"orderNumber": m[1], "status": o["status"], "customerAccountNumber": "CUST-1", "legalEntityCode": "LE-1", "onHold": bool(o["hold"]),
                    "holds": [{"holdType": o["hold"], "status": "ACTIVE"}] if o["hold"] else [], "deliveryGroups": [{"groupNumber": 1, "shipFromFacilityCode": "DC-1", "requestedEnd": None}],
                    "lines": [{"lineNumber": 1, "itemCode": o["item"], "baseUnitsPerUom": 1, "allocatedQty": o["reserved"], "releasedQty": o["released"], "backorders": bo}],
                    "commandSummary": {"PENDING": o["pending"], "FAILED": o["failed"]}}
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
    ctx = Context(settings, [Kai(), Riley(), Morgan()], FakeVerifier(), Desk(settings))
    for x in ctx.workers.values():
        x.db.create_database_if_missing()
        migrate(x.db, x.engine.worker.key, True)
    flask = create_flask(ctx)
    flask.testing = True
    r = ctx.worker("order-desk")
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
        cur.execute("UPDATE order_shortage SET open_key=NULL")
    app["engine"].objective(ACME)
    with app["db"].tx() as cur:
        cur.execute("UPDATE agent_objective SET automatic=0, daily_task_limit=10, min_units=1, next_look_at=NULL")
    return app


def look(a, who="acme.orders"):
    r = api(a, "POST", M + "/look", who)
    assert r.status_code == 200, r.json
    return r.json["opened"]


go = base.go


def case(a, cid, who="acme.orders"):
    r = api(a, "GET", f"{M}/cases/{cid}", who)
    assert r.status_code == 200, r.json
    return r.json


def advised(a, plan="OTHER_WAREHOUSE", **kw):
    [cid] = look(a)
    go(a)
    a["world"].propose("propose_backorder_plan", {"order_number": "SO-1", "plan": plan, **kw})
    go(a)
    assert case(a, cid)["status"] == "WAITING_DECISION"
    return cid


def executed(a, ref):
    a["world"].decide("EXECUTED", ref, by="acme.orders")
    a["world"].end(a["world"].last())


def age(a, cid, days):
    with a["db"].tx() as cur:
        cur.execute("UPDATE agent_case SET closed_at=closed_at - INTERVAL %s DAY, opened_at=opened_at - INTERVAL %s DAY WHERE case_uuid=%s", (days, days + 1, base.uuid.UUID(cid).bytes))


def test_a_short_order_goes_from_finding_to_reserved_stock(w):
    o = w["world"].order(short=24)
    w["world"].stock["COLA", "DC-2"] = 500
    cid = advised(w, facility="DC-2")
    task = w["world"].last()["task"]
    assert "24 short" in task and "500 in DC-2" in task and "propose_backorder_plan" in task and "simulate:" not in task
    o["pending"] = 1                                                          # inventory has the request, no answer yet
    executed(w, "stock asked again for sales order SO-1 at DC-2")
    go(w)
    c = case(w, cid)
    assert c["status"] == "CARRYING_OUT" and "still answering" in c["waitingFor"] and look(w) == []
    o.update(pending=0, short=0, reserved=24, status="ALLOCATED")
    go(w)
    c = case(w, cid)
    assert c["status"] == "CLOSED" and c["result"]["code"] == "STOCK_RESERVED" and c["advice"] == "OTHER_WAREHOUSE"
    assert c["attemptList"][0]["proposals"][0]["resultUrl"].endswith("/ui/orders/SO-1") and look(w) == []


def test_a_part_reserved_and_nothing_reserved_are_told_apart(w):
    o = w["world"].order(short=24)
    w["world"].stock["COLA", "DC-1"] = 10
    cid = advised(w, "RESERVE_AGAIN")
    executed(w, "stock asked again for sales order SO-1")
    o.update(short=14, reserved=10)
    go(w)
    assert case(w, cid)["result"]["code"] == "PART_RESERVED" and "10 reserved" in case(w, cid)["result"]["text"]
    w["world"].order("SO-1", short=24)                                         # short again: a new backorder, a new case
    cid = advised(w, "RESERVE_AGAIN")
    executed(w, "stock asked again for sales order SO-1")
    go(w)
    c = case(w, cid)
    assert c["status"] == "NEEDS_ATTENTION" and "somebody else" in c["waitingFor"]
    assert api(w, "POST", f"{M}/cases/{cid}/ask-again", "acme.service").status_code == 200


def test_a_refused_inventory_step_goes_to_a_person(w):
    o = w["world"].order()
    w["world"].stock["COLA", "DC-1"] = 100
    cid = advised(w, "RESERVE_AGAIN")
    executed(w, "stock asked again for sales order SO-1")
    o["failed"] = 1
    go(w)
    assert case(w, cid)["status"] == "NEEDS_ATTENTION" and "Inventory refused" in case(w, cid)["waitingFor"]


def test_a_part_that_ships_closes_the_case_and_the_rest_stays_quiet(w):
    o = w["world"].order(short=24, reserved=50)
    cid = advised(w, "SHIP_PART")
    o["released"] = 50
    executed(w, "reserved part of sales order SO-1 sent to the warehouse")
    go(w)
    c = case(w, cid)
    assert c["result"]["code"] == "PART_SHIPS" and "24 still wait" in c["result"]["text"] and look(w) == []
    w["world"].stock["COLA", "DC-3"] = 5                                       # now some stock could cover it
    assert len(look(w)) == 1


def test_waiting_is_quiet_until_the_day_passed_or_stock_came(w):
    w["world"].due = [{"poNumber": "PO-1", "facilityCode": "DC-1", "itemCode": "COLA", "openBaseQty": 100, "dueDate": SOON}]
    o = w["world"].order()
    cid = advised(w, "WAIT", expected_on=SOON)
    assert f"100 for DC-1 on {SOON} (PO-1)" in w["world"].last()["task"]
    o["expected"] = SOON + "T00:00:00Z"
    executed(w, f"sales order SO-1 waits for stock until {SOON}")
    go(w)
    assert case(w, cid)["result"]["code"] == "WAITS_FOR_STOCK" and look(w) == []
    age(w, cid, 8)
    assert look(w) == []                                                       # an agreed day is not overruled by the week
    o["expected"] = "2026-01-01T00:00:00Z"
    [again] = look(w)
    assert again != cid


def test_a_rejected_plan_stays_quiet_for_a_week(w):
    w["world"].order()
    cid = advised(w, "RESERVE_AGAIN")
    w["world"].decide("REJECTED", by="acme.orders", note="The customer collects it")
    w["world"].end(w["world"].last())
    go(w)
    assert case(w, cid)["result"]["code"] == "ADVICE_REJECTED"
    w["world"].stock["COLA", "DC-2"] = 500
    assert look(w) == []                                                       # a person decided: more stock does not reopen it
    age(w, cid, 8)
    assert len(look(w)) == 1


def test_an_order_that_settles_itself_costs_nothing(w):
    o = w["world"].order()
    [cid] = look(w)
    o.update(short=0, reserved=24)
    go(w)
    assert case(w, cid)["result"]["code"] == "NOT_SHORT" and not w["world"].runs
    w["world"].order("SO-2")
    [cid] = look(w)
    w["world"].orders["SO-2"].update(short=0, status="CANCELLED")
    go(w)
    assert case(w, cid)["result"]["code"] == "ORDER_OVER" and not w["world"].runs


def test_a_change_while_the_request_waits_is_followed(w):
    o = w["world"].order()
    cid = advised(w, "RESERVE_AGAIN")
    o.update(status="CANCELLED", short=0)
    go(w)
    assert case(w, cid)["status"] == "WAITING_DECISION" and "The order changed" in case(w, cid)["waitingFor"]
    with w["db"].tx() as cur:
        cur.execute("UPDATE agent_case SET facts=JSON_SET(facts, '$._handledSeenAt', '2020-01-01T00:00:00')")
    go(w)
    c = case(w, cid)
    assert c["status"] == "CLOSED" and c["result"]["code"] == "ORDER_OVER"


def test_what_is_not_a_case(w):
    w["world"].order("SO-A", short=0)
    w["world"].order("SO-B", tenant=GLOBEX)
    w["world"].order("SO-C")["pending"] = 1                                    # inventory is still answering
    w["world"].order("SO-D")["at"] = "2020-01-01T00:00:00Z"
    assert look(w) == []


def test_a_hold_is_named_and_the_stand_in_never_ships_a_held_order(w):
    w["world"].mode = "SIMULATED"
    w["world"].order(reserved=5, hold="CREDIT")
    look(w)
    go(w)
    task = w["world"].last()["task"]
    assert "on hold (CREDIT)" in task and "simulate:tool propose_backorder_plan" not in task


@pytest.mark.parametrize("stock,due,plan", [({("COLA", "DC-1"): 9, ("COLA", "DC-2"): 99}, False, "RESERVE_AGAIN"), ({("COLA", "DC-2"): 9, ("COLA", "DC-3"): 99}, False, '"facility": "DC-3"'),
                                            ({}, True, '"plan": "WAIT", "expected_on": "' + SOON)])
def test_the_stand_in_takes_the_first_plan_that_fits(w, stock, due, plan):
    w["world"].mode = "SIMULATED"
    w["world"].stock.update(stock)
    if due:
        w["world"].due = [{"poNumber": "PO-1", "facilityCode": "DC-1", "itemCode": "COLA", "openBaseQty": 100, "dueDate": SOON}]
    w["world"].order()
    look(w)
    go(w)
    assert plan in w["world"].last()["task"]


@pytest.mark.parametrize("peer", ["order-management-service", "inventory-service", "purchase-order-service", "agent-runtime"])
def test_a_stopped_service_loses_no_case(w, peer):
    w["world"].order()
    if peer != "agent-runtime":
        w["world"].down.add(peer)
        assert api(w, "POST", M + "/look", "acme.orders").status_code == 503
        w["world"].down.clear()
    [cid] = look(w)
    w["world"].down.add(peer)
    go(w, 2)
    assert case(w, cid)["status"] == "OPEN" and not w["world"].runs
    w["world"].down.clear()
    go(w)
    assert case(w, cid)["status"] == "AI_WORKING" and len(w["world"].runs) == 1


def test_a_stop_between_shortage_and_case_loses_nothing(w):
    w["world"].order()
    with w["db"].tx() as cur:
        cur.execute("INSERT INTO order_shortage (tenant_id, order_number, open_key, short_qty, found_at, created_by, updated_by) VALUES (%s,'SO-1','SO-1',24,UTC_TIMESTAMP(6),'t','t')", (ACME,))
    assert len(look(w)) == 1 and look(w) == []


def test_each_trade_sees_only_its_own_worker(w):
    for who, codes in (("acme.orders", ["order-desk"]), ("acme.service", ["order-desk"]), ("acme.buyer", ["buyer"])):
        assert [x["worker"] for x in api(w, "GET", "/api/v1/me", who).json["workers"]] == codes
    assert api(w, "GET", M + "/cases", "acme.buyer").status_code == 403
    assert api(w, "GET", "/api/v1/workers/buyer/cases", "acme.orders").status_code == 403


def test_the_pages_show_the_order(w):
    w["world"].order(short=24, reserved=6, hold="CREDIT")
    w["world"].stock["COLA", "DC-2"] = 500
    [cid] = look(w)
    page, _ = base.browser(w, "acme.orders")
    html = page.get(f"/ui/cases/{cid}").get_data(as_text=True)
    assert "24 short" in html and "DC-2 500" in html and "on hold (CREDIT)" in html and "/ui/orders/SO-1" in html
    for path, text in (("/ui/dashboard", "Morgan"), ("/ui/watch", "Smallest shortage"), ("/ui/cases?status=ALL_OPEN", "Order SO-1")):
        html = page.get(path).get_data(as_text=True)
        assert text in html and "Reorder levels" not in html and "Orders: backorders" in html
