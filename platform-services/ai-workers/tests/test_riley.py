"""Riley, the AI buyer, against a MySQL test schema of its own, with stand-ins for stock, orders, suppliers and agent-runtime."""
from __future__ import annotations

import dataclasses
import re
from datetime import timedelta

import pytest

from ai_workers.config import load_settings
from ai_workers.db import Database
from ai_workers.kai import Kai
from ai_workers.main import Context, create_flask
from ai_workers.migrations import migrate
from ai_workers.peers import Client, PeerRefused
from ai_workers.riley import Riley

import test_ai_workers as base
from test_ai_workers import ACME, GLOBEX, PEOPLE, FakeVerifier, World, api

R = "/api/v1/workers/buyer"
DBS = {"inventory": "scm_ai_inventory_pytest2_db", "procurement": "scm_ai_procurement_pytest_db"}
PEOPLE.update({"acme.buyer": (["procurement-buyer"], ACME), "acme.manager": (["procurement-manager"], ACME)})


class Market(World):
    """Stock, purchase orders and suppliers, in memory."""

    def reset(self):
        super().reset()
        self.stock: dict[tuple, int] = {}
        self.orders: dict[str, dict] = {}
        self.overdue: dict[tuple, int] = {}
        self.options = [{"supplierCode": "SUP-A", "orderQuantity": 5, "purchaseUomCode": "CS24", "totalPrice": 50, "currencyCode": "USD", "leadDays": 4, "arrivesOn": "2027-01-10",
                         "site": {"siteCode": "S1"}, "eligible": True, "reasons": []}]

    def order(self, number, status, qty, item="COLA", facility="DC-1", tenant=ACME):
        self.orders[number] = {"tenant": tenant, "status": status, "itemCode": item, "facilityCode": facility, "openBaseQty": qty}

    def call(self, ident, peer, method, path, params, body, headers):
        t = ident.tenant_id
        if peer not in ("purchase-order-service", "supplier-service") and path != "/api/v1/availability":
            return super().call(ident, peer, method, path, params, body, headers)
        assert method == "GET", "ai-workers must never write to these services"
        assert ident.client_id.startswith("scm-ai-workers-procurement-")
        if peer in self.down:
            raise base.PeerDown(peer, f"{peer} is not reachable")
        if path == "/api/v1/availability":
            q = self.stock.get((t, params["facility"], params["item"]), 0)
            return {"allocatable": q, "onHand": q}
        if path == "/api/v1/purchase-orders":
            return {"content": [], "itemTotals": [o for o in self.orders.values() if o["tenant"] == t and o["itemCode"] == params["item"]]}
        if path == "/api/v1/expected-receipts":
            q = self.overdue.get((params["facility"], params["item"]), 0)
            return {"content": [{"poNumber": "PO-LATE"}] if q else [], "totals": [{"itemCode": params["item"], "openBaseQty": q}] if q else []}
        if m := re.fullmatch(r"/api/v1/purchase-orders/(\S+)", path):
            return {"status": self.orders[m[1]]["status"]}
        if m := re.fullmatch(r"/api/v1/items/(\S+)/sources", path):
            if m[1] == "NOPE":
                raise PeerRefused(peer, 404, "RESOURCE_NOT_FOUND", "no supplier")
            lane = params["destination"] != "DC-NONE"
            return {"options": [o if lane else {**o, "site": None, "eligible": False} for o in self.options], "best": self.options[0] if lane and self.options else None}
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
    ctx = Context(settings, [Kai(), Riley()], FakeVerifier(), Market(settings))
    for x in ctx.workers.values():
        x.db.create_database_if_missing()
        migrate(x.db, x.engine.worker.key, True)
    flask = create_flask(ctx)
    flask.testing = True
    r = ctx.worker("buyer")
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
        cur.execute("UPDATE purchase_need SET open_key=NULL")
        cur.execute("UPDATE reorder_level SET lifecycle_status='INACTIVE', facility_code=CONCAT('OLD-', id)")
    app["engine"].objective(ACME)
    with app["db"].tx() as cur:
        cur.execute("UPDATE agent_objective SET automatic=0, daily_task_limit=10, min_units=1, next_look_at=NULL")
    return app


def level(a, point=100, target=200, item="COLA", facility="DC-1", who="acme.buyer"):
    r = api(a, "POST", R + "/levels", who, {"facility": facility, "item": item, "reorderPoint": point, "targetLevel": target})
    assert r.status_code == 201, r.json
    return r.json


def look(a, who="acme.buyer"):
    r = api(a, "POST", R + "/look", who)
    assert r.status_code == 200, r.json
    return r.json["opened"]


go = base.go


def case(a, cid, who="acme.buyer"):
    r = api(a, "GET", f"{R}/cases/{cid}", who)
    assert r.status_code == 200, r.json
    return r.json


def advised(a, stock=40):
    a["world"].stock[ACME, "DC-1", "COLA"] = stock
    level(a)
    [cid] = look(a)
    go(a)
    a["world"].propose("propose_purchase_order", {"supplier": "SUP-A", "lines": [{"item": "COLA", "quantity": 5, "uom": "CS24"}]})
    go(a)
    assert case(a, cid)["status"] == "WAITING_DECISION"
    return cid


def approved(a, status="DRAFT"):
    cid = advised(a)
    a["world"].order("PO-1", status, 160)
    a["world"].decide("EXECUTED", "purchase order PO-1 (DRAFT)", by="acme.buyer")
    a["world"].end(a["world"].last())
    go(a)
    return cid


def test_a_shortage_goes_from_finding_to_an_issued_order(w):
    cid = approved(w)
    task = w["world"].last()["task"]
    assert "160 are missing" in task and "find_supply_options" in task and "simulate:" not in task
    for status, words in (("DRAFT", "submits it"), ("PENDING_APPROVAL", "waits for approval"), ("APPROVED", "issues it")):
        w["world"].orders["PO-1"]["status"] = status
        go(w)
        c = case(w, cid)
        assert c["status"] == "CARRYING_OUT" and words in c["waitingFor"] and c["result"] is None        # not done before the supplier has it
        assert look(w) == []
    w["world"].orders["PO-1"]["status"] = "ISSUED"
    go(w)
    c = case(w, cid)
    assert c["status"] == "CLOSED" and c["result"]["code"] == "ORDER_ISSUED" and c["result"]["reference"] == "PO-1" and c["advice"] == "ORDER"
    assert c["attemptList"][0]["proposals"][0]["resultUrl"].endswith("/ui/orders/PO-1")
    assert look(w) == []                                                                             # the order covers it


@pytest.mark.parametrize("status", ["DRAFT", "PENDING_APPROVAL", "APPROVED", "ISSUED", "ACKNOWLEDGED", "PARTIALLY_RECEIVED"])
def test_what_is_on_order_never_triggers_a_second_order(w, status):
    w["world"].stock[ACME, "DC-1", "COLA"] = 40
    w["world"].order("PO-9", status, 61)
    level(w)
    assert look(w) == []
    [x] = api(w, "GET", R + "/levels?q=cola", "acme.buyer").json["levels"][:1]
    assert x["state"] == "COVERED" and x["position"]["position"] == 101


def test_other_orders_do_not_hide_a_shortage(w):
    w["world"].order("PO-1", "CANCELLED", 500)
    w["world"].order("PO-2", "ISSUED", 500, facility="DC-2")
    w["world"].order("PO-3", "ISSUED", 500, item="COLA-ZERO")
    w["world"].order("PO-4", "ISSUED", 500, tenant=GLOBEX)
    w["world"].stock[ACME, "DC-1", "COLA"] = 100                                                    # at the reorder point counts as short
    level(w)
    [cid] = look(w)
    assert case(w, cid)["units"] == 100


def test_one_shortage_one_case_and_the_next_shortage_a_new_one(w):
    cid = approved(w)
    assert look(w) == [] and look(w) == []
    w["world"].orders["PO-1"]["status"] = "ISSUED"
    go(w)
    w["world"].orders["PO-1"].update(status="CLOSED", openBaseQty=0)
    w["world"].stock[ACME, "DC-1", "COLA"] = 200
    assert look(w) == []
    w["world"].stock[ACME, "DC-1", "COLA"] = 90
    [again] = look(w)
    assert again != cid and look(w) == []


def test_a_rejected_shortage_stays_quiet_for_a_week_or_until_the_level_is_saved(w):
    cid = advised(w)
    w["world"].decide("REJECTED", by="acme.manager", note="Season is over")
    w["world"].end(w["world"].last())
    go(w)
    assert case(w, cid)["result"]["code"] == "ADVICE_REJECTED" and look(w) == []
    [x] = [x for x in api(w, "GET", R + "/levels", "acme.buyer").json["levels"] if x["active"]]
    assert x["quietUntil"] and x["state"] == "SHORT"
    with w["db"].tx() as cur:
        cur.execute("UPDATE agent_case SET closed_at=closed_at - INTERVAL 8 DAY, opened_at=opened_at - INTERVAL 9 DAY WHERE case_uuid=%s", (base.uuid.UUID(cid).bytes,))
        cur.execute("UPDATE reorder_level SET changed_at=changed_at - INTERVAL 9 DAY")
    assert len(look(w)) == 1


def test_saving_the_level_ends_the_quiet_time(w):
    advised(w)
    w["world"].decide("REJECTED")
    w["world"].end(w["world"].last())
    go(w)
    assert look(w) == []
    [x] = [x for x in api(w, "GET", R + "/levels", "acme.buyer").json["levels"] if x["active"]]
    assert api(w, "PUT", f"{R}/levels/{x['levelId']}", "acme.buyer", {"version": x["version"]}).status_code == 200
    assert len(look(w)) == 1


def test_a_cancelled_draft_goes_back_to_a_person_who_can_ask_again(w):
    cid = approved(w)
    w["world"].orders["PO-1"]["status"] = "CANCELLED"
    go(w, 3)
    c = case(w, cid)
    assert c["status"] == "NEEDS_ATTENTION" and "was cancelled" in c["waitingFor"] and look(w) == []
    assert sum("was cancelled" in h["note"] for h in c["history"]) == 1
    assert api(w, "POST", f"{R}/cases/{cid}/ask-again", "acme.buyer").status_code == 200
    go(w)
    c = case(w, cid)
    assert c["status"] == "AI_WORKING" and len(c["attemptList"]) == 2


def test_stock_that_arrives_before_the_question_costs_nothing(w):
    w["world"].stock[ACME, "DC-1", "COLA"] = 40
    level(w)
    [cid] = look(w)
    w["world"].stock[ACME, "DC-1", "COLA"] = 500
    go(w)
    assert case(w, cid)["result"]["code"] == "SHORTAGE_GONE" and not w["world"].runs


def test_while_a_request_waits_in_the_inbox_the_case_stays_open(w):
    cid = advised(w)
    w["world"].stock[ACME, "DC-1", "COLA"] = 500
    with w["db"].tx() as cur:
        cur.execute("UPDATE agent_case SET opened_at=opened_at - INTERVAL 1 DAY")
    go(w, 3)
    c = case(w, cid)
    assert c["status"] == "WAITING_DECISION" and "reject the request" in c["waitingFor"]
    w["world"].decide("REJECTED")
    w["world"].end(w["world"].last())
    go(w)
    assert case(w, cid)["status"] == "CLOSED"


def test_no_proposal_asks_a_person_and_a_late_delivery_is_in_the_question(w):
    w["world"].overdue["DC-1", "COLA"] = 30
    w["world"].order("PO-LATE", "ISSUED", 30)
    w["world"].stock[ACME, "DC-1", "COLA"] = 40
    level(w)
    [cid] = look(w)
    go(w)
    assert "30 is overdue (PO-LATE)" in w["world"].last()["task"]
    w["world"].end(w["world"].last(), answer="Chase PO-LATE first.")
    go(w)
    c = case(w, cid)
    assert c["status"] == "NEEDS_ATTENTION" and c["attemptList"][0]["answer"] == "Chase PO-LATE first."


def test_simulated_mode_names_the_fastest_eligible_supplier(w):
    w["world"].mode = "SIMULATED"
    w["world"].stock[ACME, "DC-1", "COLA"] = 40
    level(w)
    look(w)
    go(w)
    assert '"supplier": "SUP-A"' in w["world"].last()["task"] and "simulate:tool propose_purchase_order" in w["world"].last()["task"]


@pytest.mark.parametrize("peer", ["inventory-service", "purchase-order-service", "agent-runtime"])
def test_a_stopped_service_loses_no_case(w, peer):
    w["world"].stock[ACME, "DC-1", "COLA"] = 40
    level(w)
    if peer != "agent-runtime":
        w["world"].down.add(peer)
        assert api(w, "POST", R + "/look", "acme.buyer").status_code == 503
        w["world"].down.clear()
    [cid] = look(w)
    w["world"].down.add(peer)
    go(w, 2)
    assert case(w, cid)["status"] == "OPEN" and not w["world"].runs
    w["world"].down.clear()
    go(w)
    assert case(w, cid)["status"] == "AI_WORKING" and len(w["world"].runs) == 1


def test_a_stop_between_shortage_and_case_loses_nothing(w):
    w["world"].stock[ACME, "DC-1", "COLA"] = 40
    level(w)
    with w["db"].tx() as cur:
        cur.execute("SELECT id FROM reorder_level WHERE lifecycle_status='ACTIVE'")
        i = cur.fetchone()["id"]
        cur.execute("INSERT INTO purchase_need (tenant_id, level_id, open_key, required_qty, found_at, created_by, updated_by) VALUES (%s,%s,%s,160,UTC_TIMESTAMP(6),'t','t')", (ACME, i, i))
    assert len(look(w)) == 1


def test_a_level_is_checked_versioned_and_audited(w):
    for body, field in (({"facility": "DC-1", "item": "NOPE", "reorderPoint": 1, "targetLevel": 2}, "item"), ({"facility": "DC-NONE", "item": "COLA", "reorderPoint": 1, "targetLevel": 2}, "facility"),
                        ({"facility": "DC-1", "item": "COLA", "reorderPoint": 5, "targetLevel": 5}, "targetLevel"), ({"facility": "DC-1", "item": "COLA", "reorderPoint": -1, "targetLevel": 5}, "reorderPoint"),
                        ({"facility": "DC-1", "item": "COLA", "reorderPoint": True, "targetLevel": 5}, "reorderPoint"), ({"facility": "DC-1", "item": "../x", "reorderPoint": 1, "targetLevel": 5}, "item"),
                        ({"facility": "DC-1", "item": "COLA", "reorderPoint": 1, "targetLevel": 5, "x": 1}, "x")):
        r = api(w, "POST", R + "/levels", "acme.buyer", body)
        assert r.status_code == 400 and field in [v["field"] for v in r.json["violations"]], (body, r.json)
    x = level(w, item="cola")
    assert x["item"] == "COLA" and api(w, "POST", R + "/levels", "acme.buyer", {"facility": "DC-1", "item": "COLA", "reorderPoint": 1, "targetLevel": 2}).status_code == 409
    url = f"{R}/levels/{x['levelId']}"
    r = api(w, "PUT", url, "acme.manager", {"targetLevel": 300, "version": x["version"]})
    assert r.status_code == 200 and r.json["targetLevel"] == 300 and r.json["reorderPoint"] == 100 and r.json["changedBy"] == "acme.manager"
    assert api(w, "PUT", url, "acme.buyer", {"targetLevel": 400, "version": x["version"]}).status_code == 409
    events = w["db"].all("SELECT event_type FROM outbox_event WHERE aggregate_type='ReorderLevel' ORDER BY aggregate_id DESC, aggregate_version DESC LIMIT 2")
    assert [e["event_type"] for e in events] == ["ReorderLevelChanged", "ReorderLevelCreated"]
    w["world"].down.add("supplier-service")
    assert api(w, "POST", R + "/levels", "acme.buyer", {"facility": "DC-1", "item": "PEPSI", "reorderPoint": 1, "targetLevel": 2}).status_code == 503


def test_a_level_switched_off_ends_its_case(w):
    w["world"].stock[ACME, "DC-1", "COLA"] = 40
    x = level(w)
    [cid] = look(w)
    assert api(w, "PUT", f"{R}/levels/{x['levelId']}", "acme.buyer", {"active": False, "version": x["version"]}).status_code == 200
    go(w)
    assert case(w, cid)["result"]["code"] == "LEVEL_OFF" and look(w) == []


def test_each_trade_sees_only_its_own_worker(w):
    kai = "/api/v1/workers/inventory-controller"
    for who, own, other in (("acme.buyer", R, kai), ("acme.inventory", kai, R)):
        assert api(w, "GET", own, who).status_code == 200
        for path in ("", "/cases"):
            assert api(w, "GET", other + path, who).status_code == 403
        assert api(w, "POST", other + "/look", who).status_code == 403
        assert [x["worker"] for x in api(w, "GET", "/api/v1/workers", who).json["workers"]] == [own.rsplit("/", 1)[1]]
    for who in ("acme.governor", "acme.auditor"):
        assert len(api(w, "GET", "/api/v1/workers", who).json["workers"]) == 2
    assert api(w, "GET", kai + "/levels", "acme.governor").status_code == 404
    body = {"facility": "DC-1", "item": "COLA", "reorderPoint": 1, "targetLevel": 2}
    for who in ("acme.governor", "acme.auditor", "platform.support"):
        r = api(w, "POST", R + "/levels", who, body, {"X-Tenant-Id": ACME} if who == "platform.support" else None)
        assert r.status_code == 403, who
    assert api(w, "GET", R + "/levels", "acme.viewer").status_code == 403


def test_tenants_are_apart(w):
    cid = advised(w)
    x = api(w, "GET", R + "/levels", "acme.buyer").json["levels"][0]
    assert api(w, "GET", f"{R}/cases/{cid}", "globex.admin").status_code == 404
    assert api(w, "GET", R + "/levels", "globex.admin").json["levels"] == []
    assert api(w, "PUT", f"{R}/levels/{x['levelId']}", "globex.admin", {"version": 0}).status_code == 404


def test_each_worker_has_an_identity_of_its_own(w):
    assert Client(None, ACME, "ACME", Riley.identity).identity.client_id == "scm-ai-workers-procurement-acme"
    assert Client(None, ACME, "ACME", Riley.identity).identity.secret_env == "SCM_AI_WORKERS_PROCUREMENT_ACME_SECRET"
    assert Client(None, ACME, "ACME", Kai.identity).identity.client_id == "scm-ai-workers-acme"


# ------------------------------------------------------------------------------------------------ pages

def test_the_buyer_enters_a_level_and_follows_the_case(w):
    c, csrf = base.browser(w, "acme.buyer")
    w["world"].stock[ACME, "DC-1", "COLA"] = 40
    ref = {"Referer": "http://localhost/ui/levels"}
    form = {"_csrf": csrf, "item": "COLA", "facility": "DC-NONE", "reorderPoint": "100", "targetLevel": "200", "note": "Summer"}
    page = c.post("/ui/levels", data=form, headers=ref, follow_redirects=True).text
    assert "no supplier delivers COLA to DC-NONE" in page and 'value="DC-NONE"' in page and 'value="Summer"' in page          # nothing has to be typed twice
    page = c.post("/ui/levels", data={**form, "facility": "dc-1"}, headers=ref, follow_redirects=True).text
    assert "Saved: COLA in DC-1" in page and "Not checked yet" in page
    page = c.post("/ui/look", data={"_csrf": csrf, "worker": "buyer"}, follow_redirects=True).text
    assert "Riley looked: 1 checked, 1 new case" in page and "Kai" not in page
    [x] = [x for x in api(w, "GET", R + "/levels", "acme.buyer").json["levels"] if x["active"]]
    page = c.get("/ui/levels").text
    assert "/ui/cases/" + x["openCase"] in page and "Short" in page
    go(w)
    page = c.get("/ui/cases/" + x["openCase"]).text
    assert "Riley is working" in page and "Missing to the target" in page and "Kai" not in page
    page = c.get("/ui/levels?edit=" + x["levelId"]).text
    assert "Change COLA in DC-1" in page
    r = c.post("/ui/levels", data={"_csrf": csrf, "levelId": x["levelId"], "version": x["version"], "reorderPoint": "10", "targetLevel": "20"}, follow_redirects=True)
    assert "Saved: COLA in DC-1" in r.text and "Switched off" in r.text                                                         # the switch was not ticked
    for p in ("/ui/dashboard", "/ui/cases", "/ui/watch", "/ui/guide", "/ui/me", "/", "/ui/levels?q=none"):
        r = c.get(p)
        assert r.status_code == 200 and "None" not in re.sub(r"<[^>]*>", "", r.text), p
    assert c.get("/ui/dashboard?worker=inventory-controller").status_code == 403
    assert c.get("/ui/levels?edit=nope").status_code == 404


def test_the_settings_page_saves_exactly_what_a_browser_sends(w):
    g, _ = base.browser(w, "acme.governor")
    page = g.get("/ui/watch?worker=buyer").text
    form = next(f for f in re.findall(r"<form.*?</form>", page, re.S) if 'name="dailyTaskLimit"' in f)
    sent = {re.search(r'name="([^"]+)"', i)[1]: re.search(r'value="([^"]*)"', i)[1] for i in re.findall(r"<input[^>]*>", form) if 'type="checkbox"' not in i}
    assert "Saved." in g.post("/ui/watch", data={**sent, "dailyTaskLimit": "7"}, follow_redirects=True).text
    assert 'value="7"' in g.get("/ui/watch?worker=buyer").text


def test_people_who_see_both_workers_can_switch(w):
    g, _ = base.browser(w, "acme.governor")
    assert "What Kai watches" in g.get("/ui/watch").text and "What Riley watches" in g.get("/ui/watch?worker=buyer").text
    assert "What Riley watches" in g.get("/ui/watch").text                                             # the last one used stays
    page = g.get("/ui/levels").text
    assert "New reorder level" not in page and "Choose the AI worker" in g.get("/ui/dashboard").text
    k, _ = base.browser(w, "acme.inventory")
    assert k.get("/ui/levels").status_code == 403 and "Reorder levels" not in k.get("/ui/dashboard").text
    assert g.get("/ui/dashboard?worker=nobody").status_code == 404
    s, _ = base.browser(w, "platform.support")
    assert s.get("/ui/levels").status_code == 200
    v, _ = base.browser(w, "acme.viewer")
    assert v.get("/ui/dashboard").status_code == 403 and v.get("/").status_code == 200


def test_nobody_gets_a_link_to_a_page_that_refuses_them(w):
    buyer, _ = base.browser(w, "acme.buyer")
    auditor, _ = base.browser(w, "acme.auditor")
    assert "AI audit (runs, cost)" not in buyer.get("/ui/dashboard").text and "Cost per run in AI audit" not in buyer.get("/ui/dashboard").text
    assert "AI audit (runs, cost)" in auditor.get("/ui/dashboard").text and "Cost per run in AI audit" in auditor.get("/ui/dashboard").text
