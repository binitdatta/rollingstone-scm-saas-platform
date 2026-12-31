"""The REST API and the UI pages through Flask's test client, on the test schema of test_inbox.py (same module fixture
pattern) with a stand-in token verifier: token "tok:<username>" is the person of that name below."""
from __future__ import annotations

import dataclasses
import json
import re
import secrets
import time
import uuid

import httpx
import pytest

from approval_inbox import ui
from approval_inbox.background import provision_all
from approval_inbox.config import load_settings
from approval_inbox.db import Database
from approval_inbox.downstream import DomainClient
from approval_inbox.inbox import Inbox, apply_gateway_event
from approval_inbox.main import Context, create_flask
from approval_inbox.migrations import migrate
from approval_inbox.security import AuthError

from test_inbox import ACME, GLOBEX, Domain, FakeExchanger, created, hold_payload, po_payload

TEST_DB = "scm_ai_hitl_pytest_web_db"
PEOPLE = {
    "acme.buyer": {"roles": ["procurement-buyer"], "tenant_id": ACME},
    "acme.orders": {"roles": ["order-manager"], "tenant_id": ACME},
    "acme.governor": {"roles": ["ai-governance-admin"], "tenant_id": ACME},
    "acme.viewer": {"roles": ["tenant-viewer"], "tenant_id": ACME},
    "acme.associate": {"roles": ["warehouse-associate"], "tenant_id": ACME},
    "globex.buyer": {"roles": ["procurement-buyer"], "tenant_id": GLOBEX},
    "platform.support": {"roles": ["platform-support"]},
    "platform.admin": {"roles": ["platform-admin"]},
}


def claims_of(username: str) -> dict:
    c = {"sub": str(uuid.uuid5(uuid.NAMESPACE_DNS, username)), "preferred_username": username, "name": username.title(), "iss": "test",
         "azp": "scm-approval-inbox-web", "exp": int(time.time()) + 3600, "roles": PEOPLE[username]["roles"]}
    if PEOPLE[username].get("tenant_id"):
        c["tenant_id"] = PEOPLE[username]["tenant_id"]
    return c


class FakeVerifier:
    def decode(self, token: str, audience):
        if not token.startswith("tok:") or token[4:] not in PEOPLE:
            raise AuthError(401, "INVALID_TOKEN", "The bearer token is not valid: DecodeError")
        return claims_of(token[4:])

    def actor(self, token: str):
        from approval_inbox.security import Actor
        return Actor.from_claims(self.decode(token, None))


@pytest.fixture(scope="module")
def web():
    settings = dataclasses.replace(load_settings(), db_name=TEST_DB, dev_seed=True, tenant_sync_enabled=False, proposal_intake_enabled=False,
                                   outbox_relay_enabled=False, monitors_enabled=False)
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
    provision_all(db)
    domain, exchanger = Domain(), FakeExchanger()
    http = httpx.Client(transport=httpx.MockTransport(domain.handler))
    ctx = Context(settings, db, FakeVerifier(), Inbox(settings, db, exchanger, DomainClient(http, 5)))
    app = create_flask(ctx)
    app.testing = True
    yield {"app": app, "ctx": ctx, "db": db, "settings": settings, "domain": domain, "exchanger": exchanger}
    http.close()
    db.close()
    cleanup = Database(dataclasses.replace(settings, db_name="information_schema"))
    with cleanup.tx() as cur:
        cur.execute(f"DROP DATABASE IF EXISTS `{TEST_DB}`")
    cleanup.close()


def api(web, method: str, path: str, who: str | None, body=None, headers=None):
    h = dict(headers or {})
    if who:
        h["Authorization"] = "Bearer tok:" + who
    return web["app"].test_client().open(path, method=method, json=body, headers=h)


def propose(web, command: str, payload: dict, tenant: str = ACME) -> str:
    _, approval, raw = created(command, payload, tenant=tenant)
    assert "PENDING" in apply_gateway_event(web["db"], web["settings"], raw)
    return approval


@pytest.fixture(autouse=True)
def keycloak_knows_the_session(monkeypatch):
    """No Keycloak in these tests: every session is alive there, except in the test that ends one."""
    monkeypatch.setattr(ui, "_refresh", lambda store: True)


def signed_in(web, who: str):
    """A browser session of `who`, as the OIDC callback would leave it."""
    sid = secrets.token_urlsafe(16)
    csrf = secrets.token_urlsafe(16)
    ui.SESSIONS[sid] = {"seen": time.time(), "csrf": csrf, "tenant": None, "flash": None, "claims": claims_of(who), "exp": int(time.time()) + 3600,
                        "access_token": "tok:" + who}
    client = web["app"].test_client()
    with client.session_transaction() as s:
        s["sid"] = sid
    return client, csrf


# ------------------------------------------------------------------------------------------------------------ API

def test_api_needs_a_valid_token_and_a_reader_role(web):
    r = api(web, "GET", "/api/v1/requests", None)
    assert r.status_code == 401 and r.json["errorCode"] == "UNAUTHENTICATED" and r.mimetype == "application/problem+json"
    assert api(web, "GET", "/api/v1/requests", "nobody").status_code == 401
    r = api(web, "GET", "/api/v1/requests", "acme.associate")
    assert r.status_code == 403 and r.json["errorCode"] == "FORBIDDEN"
    r = api(web, "GET", "/api/v1/requests", "platform.support")
    assert r.status_code == 400 and r.json["errorCode"] == "TENANT_REQUIRED"
    r = api(web, "GET", "/api/v1/requests", "acme.buyer", headers={"X-Tenant-Id": GLOBEX})
    assert r.status_code == 403 and r.json["errorCode"] == "TENANT_MISMATCH"
    assert api(web, "GET", "/api/v1/requests?status=NOPE", "acme.buyer").json["errorCode"] == "INVALID_PARAMETER"
    assert api(web, "GET", "/api/v1/nothing", "acme.buyer").status_code == 404


def test_api_approve_flow_and_staff_read_only(web):
    approval = propose(web, "purchase-order.create", po_payload(25))
    mine = api(web, "GET", "/api/v1/requests?mine=true", "acme.buyer").json
    assert approval in [x["approvalId"] for x in mine["content"]]
    assert approval not in [x["approvalId"] for x in api(web, "GET", "/api/v1/requests?mine=true", "acme.orders").json["content"]]
    r = api(web, "GET", f"/api/v1/requests/{approval}", "acme.viewer").json
    staff = api(web, "POST", f"/api/v1/requests/{approval}/approve", "platform.admin", {"actionHash": r["actionHash"]}, {"X-Tenant-Id": ACME})
    assert staff.status_code == 403
    assert api(web, "POST", f"/api/v1/requests/{approval}/approve", "acme.orders", {"actionHash": r["actionHash"]}).json["errorCode"] == "NOT_AN_APPROVER"
    bad = web["app"].test_client().post(f"/api/v1/requests/{approval}/approve", data="x", headers={"Authorization": "Bearer tok:acme.buyer"})
    assert bad.status_code == 415
    web["domain"].routes[("POST", "/api/v1/purchase-orders")] = [(201, {"poNumber": "PO-77", "status": "DRAFT"})]
    ok = api(web, "POST", f"/api/v1/requests/{approval}/approve", "acme.buyer", {"actionHash": r["actionHash"], "justification": "ok"})
    assert ok.status_code == 200 and ok.json["status"] == "EXECUTED" and ok.json["outcome"]["resultRef"] == "purchase order PO-77 (DRAFT)"
    assert web["exchanger"].calls[-1] == ("tok:acme.buyer", "scm-purchase-order-service")
    assert api(web, "GET", f"/api/v1/requests/{approval}", "globex.buyer").status_code == 404
    by_p = api(web, "GET", f"/api/v1/proposals/{ok.json['proposalId']}", "platform.support", headers={"X-Tenant-Id": ACME})
    assert by_p.status_code == 200 and by_p.json["approvalId"] == approval
    c = api(web, "POST", f"/api/v1/requests/{approval}/comments", "acme.viewer", {"comment": "Seen"})
    assert c.status_code == 201


def test_api_policies_and_dashboard(web):
    assert len(api(web, "GET", "/api/v1/policies", "acme.viewer").json) == 10
    body = {"name": "Order hold", "minMagnitude": 0, "timeoutSeconds": 7200, "stages": [{"name": "Desk", "roles": ["order-manager"], "quorum": 1}]}
    assert api(web, "PUT", "/api/v1/policies/HOLD-STANDARD", "acme.buyer", body).status_code == 403
    assert api(web, "PUT", "/api/v1/policies/HOLD-STANDARD", "platform.support", body, {"X-Tenant-Id": ACME}).status_code == 403
    r = api(web, "PUT", "/api/v1/policies/HOLD-STANDARD", "acme.governor", body)
    assert r.status_code == 200 and r.json["version"] == 2 and r.json["timeoutSeconds"] == 7200
    bad = api(web, "PUT", "/api/v1/policies/HOLD-STANDARD", "acme.governor", dict(body, stages=[{"name": "Desk", "roles": ["tenant-viewer"]}]))
    assert bad.status_code == 400 and bad.json["violations"][0]["field"] == "stages[0].roles"
    assert api(web, "GET", "/api/v1/policies/NOPE", "acme.viewer").json["errorCode"] == "POLICY_NOT_FOUND"
    d = api(web, "GET", "/api/v1/dashboard", "acme.buyer").json
    assert d["counts"]["EXECUTED"] >= 1 and "myQueue" in d
    assert api(web, "GET", "/api/v1/metrics?hours=24", "acme.viewer").json["policies"]
    me = api(web, "GET", "/api/v1/me", "acme.buyer").json
    assert me["canDecide"] == ["PO-LARGE/1", "PO-STANDARD/1"] and me["canChangePolicies"] is False


# ------------------------------------------------------------------------------------------------------------ UI

def test_pages_need_sign_in(web):
    c = web["app"].test_client()
    assert c.get("/").status_code == 200
    r = c.get("/ui/inbox")
    assert r.status_code == 302 and "/oauth2/authorization/keycloak" in r.headers["Location"]
    assert "Content-Security-Policy" in c.get("/").headers


@pytest.mark.parametrize("who", ["acme.orders", "acme.governor", "acme.viewer", "platform.support"])
def test_every_page_renders(web, who):
    approval = propose(web, "order.hold.place", hold_payload("SO-UI-" + who))
    c, _ = signed_in(web, who)
    pages = ["/ui/dashboard", "/ui/requests", "/ui/requests?status=PENDING&commandType=order.hold.place", f"/ui/requests/{approval}",
             "/ui/policies", "/ui/policies/PO-LARGE", "/ui/me", "/ui/guide", "/"]
    if who != "platform.support":
        pages.append("/ui/inbox")
    else:
        pages.append("/ui/tenants")
    for p in pages:
        r = c.get(p)
        assert r.status_code == 200, (p, r.status_code, r.data[:300])
    detail = c.get(f"/ui/requests/{approval}").data.decode()
    assert ("Approve</button>" in detail) == (who == "acme.orders")
    assert ("Save as a new version" in c.get("/ui/policies/PO-LARGE").data.decode()) == (who == "acme.governor")
    assert c.get("/ui/requests/" + str(uuid.uuid4())).status_code == 404


def test_approve_and_reject_from_the_page(web):
    a1 = propose(web, "order.hold.place", hold_payload("SO-P1"))
    a2 = propose(web, "order.hold.place", hold_payload("SO-P2"))
    c, csrf = signed_in(web, "acme.orders")
    page = c.get(f"/ui/requests/{a1}").data.decode()
    h = re.search(r'name="actionHash" value="([0-9a-f]{64})"', page).group(1)
    assert c.post(f"/ui/requests/{a1}/approve", data={"actionHash": h}).status_code == 403
    web["domain"].routes[("POST", "/api/v1/orders/SO-P1/holds")] = [(201, {"orderNumber": "SO-P1"})]
    r = c.post(f"/ui/requests/{a1}/approve", data={"_csrf": csrf, "actionHash": h, "justification": ""})
    assert r.status_code == 302
    after = c.get(f"/ui/requests/{a1}").data.decode()
    assert "carried out as you" in after and "Carried out" in after
    assert web["exchanger"].calls[-1] == ("tok:acme.orders", "scm-order-management-service")
    h2 = re.search(r'name="actionHash" value="([0-9a-f]{64})"', c.get(f"/ui/requests/{a2}").data.decode()).group(1)
    c.post(f"/ui/requests/{a2}/reject", data={"_csrf": csrf, "actionHash": h2, "justification": "no"},
           headers={"Referer": f"http://localhost/ui/requests/{a2}"})
    assert "VALIDATION_FAILED" in c.get(f"/ui/requests/{a2}").data.decode()
    c.post(f"/ui/requests/{a2}/reject", data={"_csrf": csrf, "actionHash": h2, "justification": "The customer has paid in full"})
    assert "REJECTED" in c.get(f"/ui/requests/{a2}").data.decode()
    c.post(f"/ui/requests/{a2}/comment", data={"_csrf": csrf, "comment": "Closed after the call"})
    assert "Closed after the call" in c.get(f"/ui/requests/{a2}").data.decode()


def test_a_person_who_signed_out_elsewhere_decides_nothing(web, monkeypatch):
    a = propose(web, "order.hold.place", hold_payload("SO-P3"))
    c, csrf = signed_in(web, "acme.orders")
    h = re.search(r'name="actionHash" value="([0-9a-f]{64})"', c.get(f"/ui/requests/{a}").data.decode()).group(1)
    monkeypatch.setattr(ui, "_refresh", lambda store: False)
    calls = len(web["exchanger"].calls)
    r = c.post(f"/ui/requests/{a}/approve", data={"_csrf": csrf, "actionHash": h}, headers={"Referer": f"http://localhost/ui/requests/{a}"})
    assert r.status_code == 403 and "Nothing was saved" in r.text and f'href="/ui/requests/{a}"' in r.text
    assert c.get(f"/ui/requests/{a}").status_code == 302 and len(web["exchanger"].calls) == calls               # sign in again
    monkeypatch.setattr(ui, "_refresh", lambda store: True)
    again, _ = signed_in(web, "acme.orders")
    assert "PENDING" in again.get(f"/ui/requests/{a}").text


def test_policy_form_saves_a_version(web):
    c, csrf = signed_in(web, "acme.governor")
    form = {"_csrf": csrf, "name": "Purchase order", "riskTier": "STANDARD", "minMagnitude": "0", "timeoutHours": "48",
            "stageName0": "Buyer", "stageRoles0": "procurement-buyer procurement-manager", "stageQuorum0": "1",
            "rowVersion": str(web["ctx"].queries.policy(ACME, "PO-STANDARD")["rowVersion"])}
    assert c.post("/ui/policies/PO-STANDARD", data=form).status_code == 302
    p = web["ctx"].queries.policy(ACME, "PO-STANDARD")
    assert p["version"] == 2 and p["timeoutSeconds"] == 48 * 3600
    viewer, vcsrf = signed_in(web, "acme.viewer")
    r = viewer.post("/ui/policies/PO-STANDARD", data=dict(form, _csrf=vcsrf))
    assert r.status_code == 403


def test_nobody_gets_a_link_to_a_page_that_refuses_them(web):
    a = propose(web, "order.hold.place", hold_payload("SO-L1"))
    for who, sees in (("acme.orders", False), ("acme.viewer", True)):
        page = signed_in(web, who)[0].get(f"/ui/requests/{a}").text
        assert ("MCP gateway (proposals" in page, "At the gateway" in page) == (sees, sees), who


@pytest.mark.parametrize("status,stays", [(400, False), (503, True)])
def test_a_sign_in_that_ended_elsewhere_is_noticed_when_a_page_opens(web, monkeypatch, status, stays):
    c, _ = signed_in(web, "acme.buyer")
    with c.session_transaction() as s:
        store = ui.SESSIONS[s["sid"]]
    store.update(refresh_token="r", checked=0)
    monkeypatch.setattr(ui.httpx, "post", lambda *a, **k: ui.httpx.Response(status))
    r = c.get("/ui/inbox")
    assert (r.status_code == 200) is stays and (r.status_code == 302) is not stays
