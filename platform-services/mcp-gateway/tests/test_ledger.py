"""The gateway's decisions and evidence, against a real MySQL schema and mocked domain services / Keycloak.

Needs the local MySQL (SCM_LOCAL_DB_USER / SCM_LOCAL_DB_PASSWORD from infrastructure/.env). Uses its own database,
scm_mcp_registry_pytest_db, created at the start and dropped at the end. Nothing is sent to Kafka or Keycloak: the
outbox rows are checked in the database, and the token exchange is a stand-in.
"""
from __future__ import annotations

import dataclasses
import json
import uuid

import httpx
import pytest
from mcp.server.auth.middleware.auth_context import auth_context_var
from mcp.server.auth.middleware.bearer_auth import AuthenticatedUser
from mcp.server.auth.provider import AccessToken
from mcp.server.mcpserver.exceptions import ToolError

from mcp_gateway.approvals import apply_inbox_event
from mcp_gateway.background import apply_platform_event, provision_all
from mcp_gateway.config import load_settings
from mcp_gateway.db import Database
from mcp_gateway.downstream import DownstreamClient, ExchangeError
from mcp_gateway.gateway import Gateway, ProposalStateError, expire_proposals, withdraw_proposal
from mcp_gateway.governance import ApiError, Governance
from mcp_gateway.migrations import migrate
from mcp_gateway.queries import Queries
from mcp_gateway.runs import apply_run_event
from mcp_gateway.security import Actor, JwtVerifier, McpTokenVerifier
from mcp_gateway.tools import build_servers, manifests

ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
TEST_DB = "scm_mcp_registry_pytest_db"

pytestmark = pytest.mark.anyio


@pytest.fixture(scope="module")
def anyio_backend():
    return "asyncio"


class FakeExchanger:
    def __init__(self):
        self.fail: ExchangeError | None = None
        self.calls: list[str] = []

    async def exchange(self, subject_token: str, audience: str) -> str:
        self.calls.append(audience)
        if self.fail:
            raise self.fail
        return "exchanged-for-" + audience


class Downstream:
    """Scripted answers: routes[path] is a list of (status, body) consumed in order; the last one repeats."""

    def __init__(self):
        self.routes: dict[str, list[tuple[int, object]]] = {}
        self.seen: list[httpx.Request] = []

    def handler(self, request: httpx.Request) -> httpx.Response:
        self.seen.append(request)
        answers = self.routes.get(request.url.path)
        if not answers:
            return httpx.Response(404, json={"errorCode": "NOT_FOUND", "detail": "no route in test"})
        status, body = answers.pop(0) if len(answers) > 1 else answers[0]
        if isinstance(body, Exception):
            raise body
        return httpx.Response(status, json=body, headers={"Content-Type": "application/json"})


@pytest.fixture(scope="module")
def env():
    settings = dataclasses.replace(load_settings(), db_name=TEST_DB, dev_seed=True, tenant_sync_enabled=False,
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
    down = Downstream()
    exchanger = FakeExchanger()
    http = httpx.AsyncClient(transport=httpx.MockTransport(down.handler))
    gw = Gateway(settings, db, exchanger, DownstreamClient(http))
    servers = build_servers(gw, settings, McpTokenVerifier(JwtVerifier(settings)))
    import anyio
    mans = anyio.run(manifests, servers)
    provision_all(db, settings, mans)
    q = Queries(db)
    yield {"settings": settings, "db": db, "gw": gw, "servers": servers, "down": down, "exchanger": exchanger, "manifests": mans,
           "q": q, "gov": Governance(db, q)}
    db.close()
    cleanup = Database(dataclasses.replace(settings, db_name="information_schema"))
    with cleanup.tx() as cur:
        cur.execute(f"DROP DATABASE IF EXISTS `{TEST_DB}`")
    cleanup.close()


def agent(client_id: str, tenant: str | None = ACME, roles=("ai-agent", "tenant-viewer")):
    claims = {"sub": str(uuid.uuid5(uuid.NAMESPACE_DNS, client_id)), "azp": client_id, "roles": list(roles), "iss": "test-issuer",
              "preferred_username": "service-account-" + client_id}
    if tenant:
        claims["tenant_id"] = tenant
    auth_context_var.set(AuthenticatedUser(AccessToken(token="tok-" + client_id, client_id=client_id, scopes=[], subject=claims["sub"],
                                                        claims=claims)))
    return Actor.from_claims(claims)


GOVERNOR = Actor.from_claims({"sub": "g", "preferred_username": "acme.ai.governor", "roles": ["ai-governance-admin"], "tenant_id": ACME, "iss": "i"})


async def call(env, server, tool, args):
    r = await env["servers"][server].call_tool(tool, args)
    return r.structured_content if r.structured_content is not None else json.loads(r.content[0].text)


def last_call(env, tenant=ACME):
    return env["q"].tool_calls(tenant, size=1)["content"][0]


def last_event(env, tenant=ACME):
    r = env["db"].one("SELECT event_type, payload FROM outbox_event WHERE tenant_id = %s ORDER BY occurred_at DESC, event_id DESC LIMIT 1", (tenant,))
    return r["event_type"], json.loads(r["payload"])


# ---------------------------------------------------------------------------------------------- reads

async def test_read_succeeds_with_exchanged_token_and_full_evidence(env):
    agent("scm-agent-acme-buyer")
    env["down"].routes["/api/v1/purchase-orders"] = [(200, {"content": [{"poNumber": "PO-1"}], "page": 0, "size": 5, "totalElements": 1, "totalPages": 1})]
    out = await call(env, "procurement", "list_purchase_orders", {"status": "ISSUED", "size": 5})
    assert out["content"][0]["poNumber"] == "PO-1"
    req = env["down"].seen[-1]
    assert req.headers["authorization"] == "Bearer exchanged-for-scm-purchase-order-service"
    assert req.url.params["status"] == "ISSUED" and "supplier" not in req.url.params
    assert req.headers["x-correlation-id"]
    c = env["q"].tool_call(ACME, last_call(env)["invocationId"])
    assert c["status"] == "SUCCEEDED" and c["decision"] == "ALLOW" and c["agentClientId"] == "scm-agent-acme-buyer"
    assert len(c["attempts"]) == 1 and c["attempts"][0]["outcome"] == "SUCCESS" and c["attempts"][0]["httpStatus"] == 200
    assert len(c["attempts"][0]["resultHash"]) == 64 and c["attempts"][0]["resultBytes"] > 0
    assert c["arguments"]["status"] == "ISSUED" and c["durationMs"] is not None
    et, ev = last_event(env)
    assert et == "ToolCallSucceeded"
    assert ev["audit"]["category"] == "AI" and ev["audit"]["ai"]["agentId"] == "scm-agent-acme-buyer"
    assert ev["audit"]["ai"]["toolName"] == "procurement.list_purchase_orders" and ev["audit"]["ai"]["approvalStatus"] == "NOT_REQUIRED"
    assert ev["audit"]["ai"]["executionId"] == c["agentRunId"]
    assert ev["metadata"]["actorType"] == "AI_AGENT" and ev["metadata"]["actorClientId"] == "scm-agent-acme-buyer"
    m = {(x["server"], x["tool"]): x for x in env["q"].metrics(ACME)}
    assert m[("procurement", "list_purchase_orders")]["calls"] >= 1


async def test_purchase_orders_and_expected_receipts_are_filtered_by_item(env):
    agent("scm-agent-acme-buyer")
    page = {"content": [], "page": 0, "size": 25, "totalElements": 0, "totalPages": 0}
    row = {"id": 5, "poNumber": "PO-5", "status": "DRAFT", "version": 3, "createdBy": "x", "itemDeliveries": [{"openQty": 60}]}
    env["down"].routes["/api/v1/purchase-orders"] = [(200, dict(page, content=[row], itemTotals=[{"status": "DRAFT", "openBaseQty": 1440}]))]
    env["down"].routes["/api/v1/expected-receipts"] = [(200, dict(page, totals=[{"itemCode": "COLA-330-CAN", "openBaseQty": 60000}]))]
    out = await call(env, "procurement", "list_purchase_orders", {"item": "COLA-330-CAN"})
    assert out["content"] == [{"poNumber": "PO-5", "status": "DRAFT", "itemDeliveries": [{"openQty": 60}]}]
    assert out["itemTotals"][0]["openBaseQty"] == 1440 and out["totalElements"] == 0
    sent = env["down"].seen[-1].url.params
    assert sent["item"] == "COLA-330-CAN" and "q" not in sent
    out = await call(env, "procurement", "list_expected_receipts", {"facility": "DC-CHI", "item": "COLA-330-CAN"})
    sent = env["down"].seen[-1].url.params
    assert sent["item"] == "COLA-330-CAN" and sent["facility"] == "DC-CHI"
    assert out["totals"][0]["openBaseQty"] == 60000


async def test_agent_without_grant_is_denied_and_recorded(env):
    agent("scm-agent-acme-ungranted")
    with pytest.raises(ToolError, match=r"DENIED \[NO_GRANT\]"):
        await call(env, "inventory", "list_stock_balances", {})
    c = env["q"].tool_call(ACME, last_call(env)["invocationId"])
    assert c["status"] == "DENIED" and c["decision"] == "DENY" and c["reason"] == "NO_GRANT" and c["attempts"] == []
    et, ev = last_event(env)
    assert et == "ToolCallDenied" and ev["audit"]["security"]["decision"] == "DENY" and ev["audit"]["outcome"] == "DENIED"


async def test_caller_without_agent_role_is_denied(env):
    agent("scm-test-mcp-acme-viewer", roles=("tenant-viewer",))
    with pytest.raises(ToolError, match=r"NOT_AN_AGENT"):
        await call(env, "orders", "list_backorders", {})


async def test_grants_do_not_cross_tenants(env):
    agent("scm-agent-globex-buyer", tenant=GLOBEX)
    with pytest.raises(ToolError, match=r"NO_GRANT"):
        await call(env, "inventory", "get_item_availability", {"facility": "DC1", "owner": "O", "item": "I"})
    assert last_call(env, GLOBEX)["status"] == "DENIED"
    assert env["q"].tool_calls(ACME, agent="scm-agent-globex-buyer")["totalElements"] == 0


async def test_identity_without_tenant_is_refused(env):
    agent("scm-agent-x", tenant=None)
    with pytest.raises(ToolError, match="NO_TENANT"):
        await call(env, "orders", "list_backorders", {})


async def test_disabled_tool_is_denied_for_every_agent_then_enabled_again(env):
    t = env["gov"].set_enabled(ACME, GOVERNOR, "orders", "list_backorders", False, {"reason": "test switch off"}, "corr-1")
    assert t["enabled"] is False
    agent("scm-agent-acme-order-desk")
    with pytest.raises(ToolError, match="TOOL_DISABLED"):
        await call(env, "orders", "list_backorders", {})
    with pytest.raises(ApiError) as e:
        env["gov"].set_enabled(ACME, GOVERNOR, "orders", "list_backorders", False, {"reason": "again"}, "corr-2")
    assert e.value.code == "TOOL_ALREADY_DISABLED"
    with pytest.raises(ApiError) as e:
        env["gov"].set_enabled(ACME, GOVERNOR, "orders", "list_backorders", True, {"rowVersion": 0}, "corr-3")
    assert e.value.code == "STALE_VERSION"
    env["gov"].set_enabled(ACME, GOVERNOR, "orders", "list_backorders", True, {}, "corr-4")
    env["down"].routes["/api/v1/backorders"] = [(200, {"content": [], "page": 0, "size": 25, "totalElements": 0, "totalPages": 0})]
    assert (await call(env, "orders", "list_backorders", {}))["totalElements"] == 0


async def test_revoked_grant_denies_and_is_never_regranted_by_the_dev_seed(env):
    grants = env["q"].grants(ACME, agent="scm-agent-acme-order-desk", tool="list_fulfillment_orders")["content"]
    env["gov"].revoke_grant(ACME, GOVERNOR, grants[0]["id"], {"reason": "test"}, "corr-5")
    agent("scm-agent-acme-order-desk")
    with pytest.raises(ToolError, match="NO_GRANT"):
        await call(env, "orders", "list_fulfillment_orders", {})
    provision_all(env["db"], env["settings"], env["manifests"])
    assert env["q"].grants(ACME, agent="scm-agent-acme-order-desk", tool="list_fulfillment_orders")["totalElements"] == 0
    g = env["gov"].create_grant(ACME, GOVERNOR, {"agentClientId": "scm-agent-acme-order-desk", "server": "orders",
                                                 "tool": "list_fulfillment_orders"}, "corr-6")
    assert g["status"] == "ACTIVE" and g["createdBy"] == "acme.ai.governor"
    with pytest.raises(ApiError) as e:
        env["gov"].create_grant(ACME, GOVERNOR, {"agentClientId": "scm-agent-acme-order-desk", "server": "orders",
                                                 "tool": "list_fulfillment_orders"}, "corr-7")
    assert e.value.code == "GRANT_EXISTS"
    with pytest.raises(ApiError) as e:
        env["gov"].create_grant(ACME, GOVERNOR, {"agentClientId": "bob", "server": "orders", "tool": "x", "validUntil": "2001-01-01T00:00:00Z"}, "c")
    assert e.value.code == "VALIDATION_FAILED" and {v["field"] for v in e.value.violations} == {"agentClientId", "validUntil"}


async def test_read_retries_once_on_5xx(env):
    agent("scm-agent-acme-inventory-controller")
    env["down"].routes["/api/v1/holds"] = [(503, {"errorCode": "UNAVAILABLE"}), (200, {"content": [], "totalElements": 0})]
    out = await call(env, "inventory", "list_inventory_holds", {"status": "ACTIVE"})
    assert out["totalElements"] == 0
    c = env["q"].tool_call(ACME, last_call(env)["invocationId"])
    assert c["status"] == "SUCCEEDED" and [a["outcome"] for a in c["attempts"]] == ["SERVER_ERROR", "SUCCESS"]


async def test_read_fails_after_two_5xx(env):
    agent("scm-agent-acme-inventory-controller")
    env["down"].routes["/api/v1/holds"] = [(500, {"errorCode": "BOOM"})]
    with pytest.raises(ToolError, match="DOWNSTREAM_ERROR"):
        await call(env, "inventory", "list_inventory_holds", {})
    c = env["q"].tool_call(ACME, last_call(env)["invocationId"])
    assert c["status"] == "FAILED" and len(c["attempts"]) == 2 and c["reason"] == "DOWNSTREAM_ERROR"


async def test_unreachable_service(env):
    agent("scm-agent-acme-inventory-controller")
    env["down"].routes["/api/v1/holds"] = [(0, httpx.ConnectError("refused"))]
    with pytest.raises(ToolError, match="DOWNSTREAM_UNAVAILABLE"):
        await call(env, "inventory", "list_inventory_holds", {})
    assert [a["outcome"] for a in env["q"].tool_call(ACME, last_call(env)["invocationId"])["attempts"]] == ["UNREACHABLE", "UNREACHABLE"]


async def test_404_is_returned_to_the_model_without_an_exception_row(env):
    agent("scm-agent-acme-order-desk")
    env["down"].routes["/api/v1/orders/SO-404"] = [(404, {"errorCode": "ORDER_NOT_FOUND", "detail": "No sales order SO-404"})]
    with pytest.raises(ToolError, match="ORDER_NOT_FOUND: No sales order SO-404"):
        await call(env, "orders", "get_sales_order", {"order_number": "SO-404"})
    c = env["q"].tool_call(ACME, last_call(env)["invocationId"])
    assert c["status"] == "FAILED" and c["exceptions"] == [] and c["attempts"][0]["outcome"] == "CLIENT_ERROR"


async def test_downstream_403_is_an_exception(env):
    agent("scm-agent-acme-order-desk")
    env["down"].routes["/api/v1/orders/SO-403"] = [(403, {"errorCode": "FORBIDDEN", "detail": "no"})]
    with pytest.raises(ToolError, match="403"):
        await call(env, "orders", "get_sales_order", {"order_number": "SO-403"})
    assert env["q"].tool_call(ACME, last_call(env)["invocationId"])["reason"] == "DOWNSTREAM_REFUSED"


async def test_answer_over_the_size_limit_is_withheld(env):
    env["gov"].set_policy(ACME, GOVERNOR, "inventory", "list_inventory_transactions", {"timeoutSeconds": 10, "maxResultBytes": 1024}, "c")
    agent("scm-agent-acme-inventory-controller")
    env["down"].routes["/api/v1/transactions"] = [(200, {"content": ["x" * 100] * 30})]
    with pytest.raises(ToolError, match="RESULT_TOO_LARGE"):
        await call(env, "inventory", "list_inventory_transactions", {})
    c = env["q"].tool_call(ACME, last_call(env)["invocationId"])
    assert c["attempts"][0]["outcome"] == "TOO_LARGE" and len(c["attempts"]) == 1
    with pytest.raises(ApiError) as e:
        env["gov"].set_policy(ACME, GOVERNOR, "inventory", "list_inventory_transactions", {"timeoutSeconds": 0, "maxResultBytes": 10,
                                                                                         "approvalRequired": True}, "c")
    assert {v["field"] for v in e.value.violations} == {"timeoutSeconds", "maxResultBytes", "approvalRequired"}


async def test_token_exchange_failure(env):
    agent("scm-agent-acme-buyer")
    env["exchanger"].fail = ExchangeError(400, "invalid_request", "subject token not allowed")
    try:
        with pytest.raises(ToolError, match="TOKEN_EXCHANGE_FAILED"):
            await call(env, "procurement", "get_purchase_order", {"po_number": "PO-1"})
    finally:
        env["exchanger"].fail = None
    c = env["q"].tool_call(ACME, last_call(env)["invocationId"])
    assert c["reason"] == "TOKEN_EXCHANGE_FAILED" and c["attempts"] == []


async def test_invalid_arguments_never_reach_the_ledger(env):
    agent("scm-agent-acme-buyer")
    before = env["q"].tool_calls(ACME)["totalElements"]
    with pytest.raises(ToolError):
        await call(env, "procurement", "list_purchase_orders", {"size": 500})
    with pytest.raises(ToolError):
        await call(env, "procurement", "get_purchase_order", {"po_number": "../../x"})
    assert env["q"].tool_calls(ACME)["totalElements"] == before


# ---------------------------------------------------------------------------------------------- proposals

async def test_order_hold_on_shipped_order_is_refused(env):
    agent("scm-agent-acme-order-desk")
    env["down"].routes["/api/v1/orders/SO-9"] = [(200, {"orderNumber": "SO-9", "status": "SHIPPED"})]
    with pytest.raises(ToolError, match="SHIPPED"):
        await call(env, "orders", "propose_order_hold", {"order_number": "SO-9", "reason": "fraud check", "rationale": "Customer flagged twice today"})
    c = env["q"].tool_call(ACME, last_call(env)["invocationId"])
    assert c["status"] == "FAILED" and c["proposal"] is None


async def test_order_hold_refuses_a_second_active_hold_of_the_type(env):
    agent("scm-agent-acme-order-desk")
    env["down"].routes["/api/v1/orders/SO-7"] = [(200, {"orderNumber": "SO-7", "status": "PLACED",
                                                        "holds": [{"holdType": "FRAUD", "status": "ACTIVE"}]})]
    with pytest.raises(ToolError, match="already has an active FRAUD hold"):
        await call(env, "orders", "propose_order_hold", {"order_number": "SO-7", "reason": "fraud check", "hold_type": "FRAUD",
                                                         "rationale": "Customer flagged twice today"})
    r = await call(env, "orders", "propose_order_hold", {"order_number": "SO-7", "reason": "credit check", "hold_type": "CREDIT",
                                                         "reason_code": "over-limit", "rationale": "Balance above the credit limit"})
    body = env["q"].proposal(ACME, r["proposalId"])["payload"]["intendedCall"]["body"]
    assert body == {"holdType": "CREDIT", "reasonCode": "OVER-LIMIT", "comment": "credit check"}


async def test_order_hold_proposal_is_recorded_not_executed(env):
    agent("scm-agent-acme-order-desk")
    env["down"].routes["/api/v1/orders/SO-1"] = [(200, {"orderNumber": "SO-1", "status": "PLACED", "revision": 3})]
    n_requests = len(env["down"].seen)
    r = await call(env, "orders", "propose_order_hold", {"order_number": "SO-1", "reason": "address check",
                                                         "rationale": "Ship-to differs from the last 12 orders", "request_key": "hold-SO-1"})
    assert r["status"] == "PENDING_APPROVAL" and "Nothing has changed" in r["note"] and len(r["actionHash"]) == 64
    assert [x.method for x in env["down"].seen[n_requests:]] == ["GET"]
    p = env["q"].proposal(ACME, r["proposalId"])
    assert p["commandType"] == "order.hold.place" and p["targetService"] == "order-management-service"
    assert p["payload"]["orderStatusSeen"] == "PLACED" and p["payload"]["revisionSeen"] == 3
    assert p["payload"]["intendedCall"] == {"method": "POST", "path": "/api/v1/orders/SO-1/holds",
                                            "body": {"holdType": "MANUAL", "reasonCode": "AGENT-REVIEW", "comment": "address check"}}
    c = env["q"].tool_call(ACME, p["invocationId"])
    assert c["status"] == "PROPOSED" and c["proposal"]["proposalId"] == r["proposalId"]
    assert [a["outcome"] for a in c["attempts"]] == ["SUCCESS", "PROPOSED"]
    et, ev = last_event(env)
    assert et == "ProposalCreated" and ev["audit"]["outcome"] == "PENDING"
    assert ev["audit"]["ai"]["approvalRequired"] is True and ev["audit"]["ai"]["approvalId"] == r["approvalId"]

    again = await call(env, "orders", "propose_order_hold", {"order_number": "SO-1", "reason": "address check",
                                                             "rationale": "Ship-to differs from the last 12 orders", "request_key": "hold-SO-1"})
    assert again["proposalId"] == r["proposalId"] and again["replayed"] is True
    assert last_call(env)["status"] == "DUPLICATE"
    with pytest.raises(ToolError, match="IDEMPOTENCY_KEY_REUSED"):
        await call(env, "orders", "propose_order_hold", {"order_number": "SO-1", "reason": "other reason",
                                                         "rationale": "Ship-to differs from the last 12 orders", "request_key": "hold-SO-1"})

    op = Actor.from_claims({"sub": "o", "preferred_username": "acme.ai.operator", "roles": ["ai-agent-operator"], "tenant_id": ACME, "iss": "i"})
    w = withdraw_proposal(env["db"], ACME, r["proposalId"], op, "duplicate of a manual hold")
    assert w["status"] == "WITHDRAWN"
    p = env["q"].proposal(ACME, r["proposalId"])
    assert p["decidedBy"] == "acme.ai.operator" and p["decisionNote"] == "duplicate of a manual hold"
    with pytest.raises(ProposalStateError) as e:
        withdraw_proposal(env["db"], ACME, r["proposalId"], op, "again")
    assert e.value.code == "PROPOSAL_ALREADY_DECIDED"
    with pytest.raises(ProposalStateError):
        withdraw_proposal(env["db"], GLOBEX, r["proposalId"], op, "other tenant")


async def test_inventory_adjustment_targets_exactly_one_balance(env):
    agent("scm-agent-acme-inventory-controller")
    two = [{"id": 1, "lotCode": "L1", "statusCode": "AVAILABLE", "onHand": 5, "available": 5, "uom": "EA"},
           {"id": 2, "lotCode": "L2", "statusCode": "AVAILABLE", "onHand": 2, "available": 2, "uom": "EA"}]
    one = [{"id": 7, "lotCode": "L1", "statusCode": "AVAILABLE", "onHand": 7, "available": 5, "allocated": 2, "uom": "EA", "version": 4}]
    base = {"facility": "DC-CHI", "owner": "ACME", "item": "SKU-1", "location": "A-01-01", "uom": "EA", "reason_code": "CYCLE-COUNT",
            "rationale": "Cycle count found fewer units than the system shows"}
    env["down"].routes["/api/v1/stock-balances"] = [(200, {"content": two})]
    with pytest.raises(ToolError, match="2 balances match"):
        await call(env, "inventory", "propose_inventory_adjustment", dict(base, quantity_delta=-1))
    env["down"].routes["/api/v1/stock-balances"] = [(200, {"content": one})]
    with pytest.raises(ToolError, match="only 5 is available"):
        await call(env, "inventory", "propose_inventory_adjustment", dict(base, quantity_delta=-6, lot="L1"))
    assert env["down"].seen[-1].url.params["lot"] == "L1" and env["down"].seen[-1].url.params["includeEmpty"] == "true"
    with pytest.raises(ToolError, match="base unit EA"):
        await call(env, "inventory", "propose_inventory_adjustment", dict(base, quantity_delta=-1, uom="CS", lot="L1"))
    env["down"].routes["/api/v1/stock-balances"] = [(200, {"content": []})]
    with pytest.raises(ToolError, match="No stock balance"):
        await call(env, "inventory", "propose_inventory_adjustment", dict(base, quantity_delta=3, lot="L9"))
    env["down"].routes["/api/v1/stock-balances"] = [(200, {"content": one})]
    r = await call(env, "inventory", "propose_inventory_adjustment", dict(base, quantity_delta=-3, lot="L1"))
    p = env["q"].proposal(ACME, r["proposalId"])
    assert p["payload"]["balanceId"] == 7 and p["payload"]["observedAvailable"] == 5 and p["payload"]["balanceVersionSeen"] == 4
    assert p["payload"]["intendedCall"]["body"] == {"balanceId": 7, "quantityDelta": -3, "reasonCode": "CYCLE-COUNT"}


VAR = {"varianceId": 71, "status": "OPEN", "planNumber": "CNT-1", "planStatus": "RELEASED", "facilityCode": "DC-CHI", "locationCode": "A-01-01",
       "ownerCode": "ACME-US", "itemCode": "SKU-1", "lotCode": "L1", "uom": "EA", "round": 1, "counted": 95, "systemQty": 100, "variance": -5,
       "canAccept": True, "canRecount": True, "correctedSinceCount": False, "movedSinceCount": 20, "adjustmentPending": None,
       "stockNow": {"onHand": 120, "available": 110}}
WHY = "Counted 95 against 100 and nothing else moved"


async def test_variance_decision_is_checked_against_the_difference_as_it_is_now(env):
    agent("scm-agent-acme-inventory-controller")

    async def propose(decision="ACCEPT", **changed):
        env["down"].routes["/api/v1/count-variances/71"] = [(200, dict(VAR, **changed))]
        return await call(env, "inventory", "propose_variance_decision", {"variance_id": 71, "decision": decision, "rationale": WHY})

    with pytest.raises(ToolError, match="decided already"):
        await propose(status="ACCEPTED")
    with pytest.raises(ToolError, match="corrected after this count"):
        await propose(correctedSinceCount=True)
    with pytest.raises(ToolError, match="ADJ-9 of the same stock still waits"):
        await propose(adjustmentPending="ADJ-9")
    with pytest.raises(ToolError, match="only 3 is free"):
        await propose(stockNow={"onHand": 120, "available": 3})
    with pytest.raises(ToolError, match="propose_stock_count"):
        await propose("RECOUNT", canRecount=False, planStatus="CLOSED")
    with pytest.raises(ToolError, match="hidden from you"):
        await propose(variance=None)
    p = env["q"].proposal(ACME, (await propose())["proposalId"])
    assert p["summary"] == "Accept the count of SKU-1 at A-01-01 (DC-CHI, owner ACME-US, lot L1): counted 95, system 100, correct stock by -5 EA"
    assert p["commandType"] == "inventory.variance.decide" and p["payload"]["intendedCall"]["path"] == "/api/v1/count-variances/71/accept"
    p = env["q"].proposal(ACME, (await propose("RECOUNT"))["proposalId"])
    assert p["payload"]["intendedCall"]["path"] == "/api/v1/count-variances/71/reject" and p["summary"].startswith("Recount SKU-1 at A-01-01")
    env["down"].routes["/api/v1/count-variances/72"] = [(404, {"errorCode": "NOT_FOUND"})]
    with pytest.raises(ToolError, match="no count difference 72"):
        await call(env, "inventory", "propose_variance_decision", {"variance_id": 72, "decision": "ACCEPT", "rationale": WHY})
    agent("scm-agent-acme-buyer")        # the AI buyer reads stock, but has no grant for counts
    with pytest.raises(ToolError, match="(?i)grant"):
        await call(env, "inventory", "get_count_variance", {"variance_id": 71})


async def test_stock_count_proposal_names_known_locations_once(env):
    agent("scm-agent-acme-inventory-controller")
    args = {"facility": "DC-CHI", "locations": ["A-01-01", "A-01-02"], "item": "SKU-1", "rationale": "The ERP holds 30 more than we do"}
    env["down"].routes["/api/v1/stock-balances"] = [(200, {"content": []})]
    with pytest.raises(ToolError, match="No stock was ever kept at A-01-01, A-01-02"):
        await call(env, "inventory", "propose_stock_count", args)
    with pytest.raises(ToolError, match="listed twice"):
        await call(env, "inventory", "propose_stock_count", dict(args, locations=["A-01-01", "A-01-01"]))
    env["down"].routes["/api/v1/stock-balances"] = [(200, {"content": [{"itemCode": "SKU-1", "onHand": 7}, {"itemCode": "SKU-2", "onHand": 9}]})]
    p = env["q"].proposal(ACME, (await call(env, "inventory", "propose_stock_count", args))["proposalId"])
    assert p["summary"] == "Count SKU-1 at 2 locations in DC-CHI: A-01-01, A-01-02" and p["payload"]["systemOnHandSeen"] == {"A-01-01": 7, "A-01-02": 7}
    assert p["payload"]["intendedCall"] == {"method": "POST", "path": "/api/v1/count-plans",
                                            "body": {"facilityCode": "DC-CHI", "countType": "BLIND", "locationCodes": ["A-01-01", "A-01-02"], "itemCode": "SKU-1"}}


async def test_purchase_order_proposal_and_expiry(env):
    agent("scm-agent-acme-buyer")
    args = {"supplier": "SUP-1", "facility": "DC-CHI", "need_by_date": "2099-01-15", "rationale": "Below reorder point for two weeks",
            "lines": [{"item": "SKU-1", "quantity": 48, "uom": "EA"}, {"item": "SKU-2", "quantity": 2, "uom": "CS24", "unit_price": 9.75}]}
    with pytest.raises(ToolError, match="appears twice"):
        await call(env, "procurement", "propose_purchase_order", dict(args, lines=args["lines"] + [args["lines"][0]]))
    with pytest.raises(ToolError, match="past"):
        await call(env, "procurement", "propose_purchase_order", dict(args, need_by_date="2001-01-01"))
    env["down"].routes["/api/v1/purchase-orders"] = [(200, {"content": []})]
    with pytest.raises(ToolError, match="no earlier purchase order.*supplier_site, organization, legal_entity, currency, order_type"):
        await call(env, "procurement", "propose_purchase_order", args)
    last = {"poNumber": "PO-7", "orderTypeCode": "STANDARD", "organizationCode": "ORG-1", "legalEntityCode": "LE-1",
            "supplierSiteCode": "SITE-A", "currencyCode": "USD", "incotermCode": "FOB"}
    env["down"].routes["/api/v1/purchase-orders"] = [(200, {"content": [last]})]
    env["down"].routes["/api/v1/purchase-orders/PO-7"] = [(200, dict(last, lines=[{"itemCode": "SKU-1", "uomCode": "EA", "supplierSku": "S-1"}]))]
    r = await call(env, "procurement", "propose_purchase_order", dict(args, currency="EUR", request_key="po-full"))
    body = env["q"].proposal(ACME, r["proposalId"])["payload"]["intendedCall"]["body"]
    assert body == {"orderTypeCode": "STANDARD", "organizationCode": "ORG-1", "legalEntityCode": "LE-1", "supplierCode": "SUP-1",
                    "supplierSiteCode": "SITE-A", "currencyCode": "EUR", "incotermCode": "FOB",
                    "lines": [{"itemCode": "SKU-1", "quantity": 48, "uomCode": "EA", "facilityCode": "DC-CHI", "deliveryDate": "2099-01-15",
                               "supplierSku": "S-1"},
                              {"itemCode": "SKU-2", "quantity": 2, "uomCode": "CS24", "facilityCode": "DC-CHI", "deliveryDate": "2099-01-15",
                               "unitPrice": 9.75}]}
    assert env["down"].seen[-2].url.params["supplier"] == "SUP-1"
    gw0 = Gateway(dataclasses.replace(env["settings"], proposal_ttl_hours=0), env["db"], env["exchanger"], env["gw"].downstream)
    servers0 = build_servers(gw0, env["settings"], McpTokenVerifier(JwtVerifier(env["settings"])))
    r = await servers0["procurement"].call_tool("propose_purchase_order", args)
    r = r.structured_content
    assert "48 EA SKU-1" in env["q"].proposal(ACME, r["proposalId"])["summary"]
    assert expire_proposals(env["db"]) >= 1
    p = env["q"].proposal(ACME, r["proposalId"])
    assert p["status"] == "EXPIRED" and p["decidedBy"] == "mcp-gateway"
    et, _ = last_event(env)
    assert et == "ProposalExpired"


async def test_availability_without_an_owner(env):
    agent("scm-agent-acme-buyer")
    env["down"].routes["/api/v1/availability"] = [(200, {"onHand": 5, "ownerCode": None, "byOwner": []})]
    await call(env, "inventory", "get_item_availability", {"facility": "DC-CHI", "item": "SKU-1"})
    assert "owner" not in env["down"].seen[-1].url.params
    await call(env, "inventory", "get_item_availability", {"facility": "DC-CHI", "item": "SKU-1", "owner": "ACME-US"})
    assert env["down"].seen[-1].url.params["owner"] == "ACME-US"


async def test_a_cancelled_run_withdraws_its_pending_proposals_only(env):
    agent("scm-agent-acme-order-desk")
    env["down"].routes["/api/v1/orders/SO-6"] = [(200, {"orderNumber": "SO-6", "status": "PLACED"})]
    db, q = env["db"], env["q"]
    made = [await call(env, "orders", "propose_order_hold", {"order_number": "SO-6", "reason": "check", "hold_type": t,
                                                             "rationale": "Needs a second look"}) for t in ("CREDIT", "FRAUD", "MANUAL")]
    ids = [m["proposalId"] for m in made]
    runs = [uuid.uuid4(), uuid.uuid4()]
    with db.tx() as cur:        # the first two proposals belong to one run, the third to another
        for pid, run in zip(ids, (runs[0], runs[0], runs[1])):
            cur.execute("SELECT request_id FROM business_command WHERE tenant_id=%s AND command_uuid=%s", (ACME, uuid.UUID(pid).bytes))
            cur.execute("UPDATE tool_request SET agent_run_uuid=%s WHERE tenant_id=%s AND id=%s", (run.bytes, ACME, cur.fetchone()["request_id"]))

    def ended(event_type, run, tenant=ACME, client="scm-agent-acme-order-desk"):
        return json.dumps({"eventId": str(uuid.uuid4()), "eventType": event_type, "tenantId": tenant, "aggregateType": "AgentRun",
                           "payload": {"runId": str(run), "agentClientId": client}})

    apply_inbox_event(db, inbox_event("ApprovalRequestApproved", ids[1], decidedBy="acme.orders"))
    assert apply_run_event(db, ended("AgentRunFailed", runs[0])).startswith("ignored")
    assert apply_run_event(db, ended("AgentRunCancelled", runs[0], tenant=GLOBEX)).startswith("ignored")
    assert apply_run_event(db, ended("AgentRunCancelled", runs[0], client="scm-agent-acme-buyer")).startswith("ignored")
    assert apply_run_event(db, ended("AgentRunCancelled", runs[0])).endswith("1 proposal(s) withdrawn")
    p = q.proposal(ACME, ids[0])
    assert p["status"] == "WITHDRAWN" and p["decidedBy"] == "agent-runtime" and "cancelled" in p["decisionNote"]
    assert last_event(env)[0] == "ProposalWithdrawn"
    assert q.proposal(ACME, ids[1])["status"] == "APPROVED" and q.proposal(ACME, ids[2])["status"] == "PENDING_APPROVAL"
    assert apply_run_event(db, ended("AgentRunCancelled", runs[0])).startswith("ignored")
    assert apply_run_event(db, "[]").startswith("ignored") and apply_run_event(db, "x").startswith("ignored")


def inbox_event(event_type, proposal_id, **payload):
    return json.dumps({"eventId": str(uuid.uuid4()), "eventType": event_type, "tenantId": ACME, "aggregateType": "ApprovalRequest",
                       "payload": dict(payload, proposalId=proposal_id)})


async def test_inbox_decisions_drive_the_proposal_status(env):
    agent("scm-agent-acme-order-desk")
    env["down"].routes["/api/v1/orders/SO-5"] = [(200, {"orderNumber": "SO-5", "status": "PLACED"})]
    a = await call(env, "orders", "propose_order_hold", {"order_number": "SO-5", "reason": "check", "rationale": "Needs a second look"})
    b = await call(env, "orders", "propose_order_hold", {"order_number": "SO-5", "reason": "check", "hold_type": "CREDIT",
                                                         "rationale": "Needs a second look"})
    db, q = env["db"], env["q"]
    assert apply_inbox_event(db, inbox_event("ApprovalActionFailed", a["proposalId"], error="x")).endswith("ignored, proposal is PENDING_APPROVAL")
    ev = inbox_event("ApprovalRequestApproved", a["proposalId"], decidedBy="acme.orders", note="ok")
    assert apply_inbox_event(db, ev).endswith("PENDING_APPROVAL -> APPROVED")
    assert apply_inbox_event(db, ev) == "duplicate"
    p = q.proposal(ACME, a["proposalId"])
    assert p["status"] == "APPROVED" and p["decidedBy"] == "acme.orders"
    with pytest.raises(ProposalStateError, match="APPROVED"):
        withdraw_proposal(db, ACME, a["proposalId"], Actor.from_claims({"sub": "u", "preferred_username": "acme.ai.operator"}), "too late")
    assert apply_inbox_event(db, inbox_event("ApprovalActionFailed", a["proposalId"], executedBy="acme.orders",
                                             error="HOLD_ALREADY_ACTIVE: x")).endswith("APPROVED -> FAILED")
    assert apply_inbox_event(db, inbox_event("ApprovalActionExecuted", a["proposalId"], executedBy="acme.orders",
                                             resultRef="hold 12 on SO-5")).endswith("FAILED -> EXECUTED")
    p = q.proposal(ACME, a["proposalId"])
    assert p["status"] == "EXECUTED" and p["decisionNote"] == "hold 12 on SO-5" and p["decidedBy"] == "acme.orders"
    assert apply_inbox_event(db, inbox_event("ApprovalRequestRejected", b["proposalId"], decidedBy="acme.finance",
                                             note="not needed")).endswith("-> REJECTED")
    assert q.proposal(ACME, b["proposalId"])["decisionNote"] == "not needed"
    assert apply_inbox_event(db, inbox_event("ApprovalRequestCancelled", b["proposalId"])).startswith("ignored")
    assert apply_inbox_event(db, inbox_event("ApprovalRequestApproved", str(uuid.uuid4()))) == "ignored: unknown proposal"


async def test_evidence_tables_are_append_only(env):
    import pymysql
    for table in ("authorization_check", "tool_result", "approval_binding"):
        with pytest.raises(pymysql.err.OperationalError, match="append-only"):
            with env["db"].tx() as cur:
                cur.execute(f"UPDATE {table} SET created_by = 'x' WHERE tenant_id = %s", (ACME,))
        with pytest.raises(pymysql.err.OperationalError, match="append-only"):
            with env["db"].tx() as cur:
                cur.execute(f"DELETE FROM {table} WHERE tenant_id = %s", (ACME,))


# ---------------------------------------------------------------------------------------------- tenants

def platform_event(event_type, tenant_id, code, status, version, event_id=None):
    return json.dumps({"eventId": event_id or str(uuid.uuid4()), "eventType": event_type, "aggregateType": "Tenant",
                       "aggregateVersion": version, "payload": {"tenantId": tenant_id, "tenantCode": code, "status": status}})


async def test_tenant_lifecycle_from_platform_events(env):
    s, db, m = env["settings"], env["db"], env["manifests"]
    eid = str(uuid.uuid4())
    assert apply_platform_event(db, s, m, platform_event("TenantSuspended", GLOBEX, "GLOBEX", "SUSPENDED", 5, eid)) == "GLOBEX: ACTIVE -> SUSPENDED"
    assert apply_platform_event(db, s, m, platform_event("TenantSuspended", GLOBEX, "GLOBEX", "SUSPENDED", 5, eid)) == "duplicate"
    assert apply_platform_event(db, s, m, platform_event("TenantUpdated", GLOBEX, "GLOBEX", "ACTIVE", 3)) == "stale"
    agent("scm-agent-globex-buyer", tenant=GLOBEX)
    with pytest.raises(ToolError, match="TENANT_NOT_ACTIVE"):
        await call(env, "procurement", "list_purchase_orders", {})
    assert apply_platform_event(db, s, m, platform_event("TenantResumed", GLOBEX, "GLOBEX", "ACTIVE", 6)) == "GLOBEX: SUSPENDED -> ACTIVE"
    new = str(uuid.uuid4())
    assert apply_platform_event(db, s, m, platform_event("TenantCreated", new, "INITECH", "PROVISIONING", 1)) == "ignored: tenant not live yet"
    assert apply_platform_event(db, s, m, platform_event("TenantActivated", new, "INITECH", "ACTIVE", 2)) == "INITECH: None -> ACTIVE"
    assert {x["serverCode"] for x in env["q"].servers(new)} == {"inventory", "orders", "procurement", "warehouse"}
    assert env["q"].grants(new)["totalElements"] == 0
    assert apply_platform_event(db, s, m, "not json") == "ignored: not JSON"
    assert apply_platform_event(db, s, m, json.dumps({"eventId": str(uuid.uuid4()), "eventType": "UserCreated", "aggregateType": "User"})).startswith("ignored")
    assert apply_platform_event(db, s, m, platform_event("TenantDecommissioned", new, "INITECH", "DECOMMISSIONED", 9)) == "INITECH: ACTIVE -> OFFBOARDED"


# ---------------------------------------------------------------------------------------------- waves

async def test_a_wave_is_proposed_only_with_orders_that_can_go(env):
    agent("scm-agent-acme-wave-planner")
    row = {"orderNumber": "SO-1", "priority": 50, "shipBy": None, "lines": 2, "units": 12, "blocked": None}
    rows = [dict(row, outboundNumber="OB-1", shipBy="2027-01-02T10:00:00Z"), dict(row, outboundNumber="OB-2", lines=5), dict(row, outboundNumber="OB-3", blocked="on hold: QA"),
            dict(row, outboundNumber="OB-4")]
    env["down"].routes["/api/v1/waves/candidates"] = [(200, {"facilityCode": "DC-1", "orders": rows, "limits": {"maxOrders": 50, "maxOrderLines": 500},
                                                             "templates": [{"code": "SMALL", "maxOrders": 2, "maxOrderLines": 6}]})]
    base = {"facility": "DC-1", "rationale": "Both leave today and the pickers have little to do"}

    async def wave(*orders, **more):
        return await call(env, "warehouse", "propose_wave", dict(base, orders=list(orders), **more))

    for orders, more, text in ((("OB-9",), {}, "Not waiting at DC-1: OB-9"), (("OB-1", "OB-3"), {}, "on hold: QA"), (("OB-1",), {"template": "NOPE"}, "no active wave template"),
                               (("OB-1", "OB-2"), {"template": "SMALL"}, "2 orders with 7 lines; the most is 2 orders and 6 lines")):
        with pytest.raises(ToolError, match=text):
            await wave(*orders, **more)
    r = await wave("OB-1", "OB-2", "OB-1")                                      # named twice: in the wave once
    p = env["q"].proposal(ACME, r["proposalId"])
    assert p["payload"]["orderCount"] == 2 and p["payload"]["leftWaiting"] == 1
    assert p["payload"]["intendedCall"] == {"method": "POST", "path": "/api/v1/waves/release",
                                            "body": {"facilityCode": "DC-1", "outboundNumbers": ["OB-1", "OB-2"], "comment": "Proposed by the AI wave planner"}}
    assert "Release 2 orders at DC-1 to picking as one wave: 7 lines, 24 units" in p["summary"]
    assert all(x.method == "GET" for x in env["down"].seen if "/waves" in x.url.path)


async def test_only_the_wave_planner_may_propose_a_wave(env):
    agent("scm-agent-acme-buyer")
    with pytest.raises(ToolError):
        await call(env, "warehouse", "propose_wave", {"facility": "DC-1", "orders": ["OB-1"], "rationale": "The buyer has no grant for this"})


def test_quantities_are_written_in_full():
    from mcp_gateway.tools import qty
    assert [qty(x) for x in (0, None, 24.0, 1234567.0, 215389.5, 1000000, -7.0, 0.6)] == ["0", "0", "24", "1234567", "215389.5", "1000000", "-7", "0.6"]
