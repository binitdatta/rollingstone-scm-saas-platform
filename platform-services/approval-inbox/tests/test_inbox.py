"""The approval inbox's decisions and evidence, against a real MySQL schema with Keycloak and the domain services stubbed.

Needs the local MySQL (SCM_LOCAL_DB_USER / SCM_LOCAL_DB_PASSWORD from infrastructure/.env). Uses its own database,
scm_ai_hitl_pytest_db, created at the start and dropped at the end. Nothing is sent to Kafka or Keycloak: outbox rows
are checked in the database, the token exchange and the domain services are stand-ins.
"""
from __future__ import annotations

import dataclasses
import json
import uuid
from datetime import timedelta

import httpx
import pymysql
import pytest

from approval_inbox.background import apply_platform_event, provision_all
from approval_inbox.config import load_settings
from approval_inbox.db import Database
from approval_inbox.downstream import DomainClient, ExchangeError
from approval_inbox.inbox import Inbox, InboxError, action_hash, apply_gateway_event, expire_requests
from approval_inbox.migrations import migrate
from approval_inbox.outbox import audit_envelope, iso, now_utc
from approval_inbox.policies import PolicyError
from approval_inbox.queries import NotFound, Queries
from approval_inbox.security import Actor

ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f"
TEST_DB = "scm_ai_hitl_pytest_db"


class FakeExchanger:
    def __init__(self):
        self.fail: ExchangeError | None = None
        self.calls: list[tuple[str, str]] = []

    def exchange(self, subject_token: str, audience: str) -> str:
        self.calls.append((subject_token, audience))
        if self.fail:
            raise self.fail
        return "exchanged-for-" + audience


class Domain:
    """Scripted answers per (method, path): a list consumed in order; the last one repeats."""

    def __init__(self):
        self.routes: dict[tuple[str, str], list[tuple[int, object]]] = {}
        self.seen: list[httpx.Request] = []

    def handler(self, request: httpx.Request) -> httpx.Response:
        self.seen.append(request)
        answers = self.routes.get((request.method, request.url.path))
        if not answers:
            return httpx.Response(404, json={"errorCode": "NOT_FOUND", "detail": "no route in test"})
        status, body = answers.pop(0) if len(answers) > 1 else answers[0]
        if isinstance(body, Exception):
            raise body
        return httpx.Response(status, json=body)


@pytest.fixture(scope="module")
def env():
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
    domain = Domain()
    exchanger = FakeExchanger()
    http = httpx.Client(transport=httpx.MockTransport(domain.handler))
    inbox = Inbox(settings, db, exchanger, DomainClient(http, 5))
    yield {"settings": settings, "db": db, "inbox": inbox, "domain": domain, "exchanger": exchanger, "q": Queries(db, settings)}
    http.close()
    db.close()
    cleanup = Database(dataclasses.replace(settings, db_name="information_schema"))
    with cleanup.tx() as cur:
        cur.execute(f"DROP DATABASE IF EXISTS `{TEST_DB}`")
    cleanup.close()


def person(username: str, *roles: str, tenant: str | None = ACME) -> Actor:
    claims = {"sub": str(uuid.uuid5(uuid.NAMESPACE_DNS, username)), "preferred_username": username, "azp": "scm-approval-inbox-web",
              "roles": list(roles), "iss": "test-issuer"}
    if tenant:
        claims["tenant_id"] = tenant
    return Actor.from_claims(claims)


BUYER = person("acme.buyer", "procurement-buyer")
BUYER2 = person("acme.buyer2", "procurement-buyer")
PROC = person("acme.procurement", "procurement-manager")
PROC2 = person("acme.procurement2", "procurement-manager")
ORDERS = person("acme.orders", "order-manager")
CONTROLLER = person("acme.controller", "inventory-controller")
MANAGER = person("acme.manager", "warehouse-manager")
GOVERNOR = person("acme.ai.governor", "ai-governance-admin")


def po_payload(qty: int = 100, supplier: str = "SUP-1") -> dict:
    lines = [{"item": "ITEM-1", "quantity": qty, "uom": "EA"}]
    return {"supplier": supplier, "facility": "DC1", "needByDate": "2027-01-15", "lines": lines, "headerFrom": "PO-0001", "totalQuantity": qty,
            "intendedCall": {"method": "POST", "path": "/api/v1/purchase-orders",
                             "body": {"orderTypeCode": "STANDARD", "organizationCode": "ORG1", "legalEntityCode": "LE1", "supplierCode": supplier,
                                      "supplierSiteCode": "SITE1", "currencyCode": "USD",
                                      "lines": [{"itemCode": "ITEM-1", "quantity": qty, "uomCode": "EA", "facilityCode": "DC1",
                                                 "deliveryDate": "2027-01-15", "supplierSku": "SKU-1"}]}}}


def hold_payload(order: str = "SO-1", hold_type: str = "MANUAL") -> dict:
    return {"orderNumber": order, "orderStatusSeen": "PLACED", "revisionSeen": 1, "holdType": hold_type, "reasonCode": "AGENT-REVIEW",
            "reason": "Prüfung nötig", "intendedCall": {"method": "POST", "path": f"/api/v1/orders/{order}/holds",
                                                       "body": {"holdType": hold_type, "reasonCode": "AGENT-REVIEW", "comment": "Prüfung nötig"}}}


def adj_payload(delta: int = -5) -> dict:
    return {"facility": "DC1", "owner": "ACME", "item": "ITEM-1", "location": "A-01", "lot": None, "status": "AVAILABLE", "lpn": None, "uom": "EA",
            "quantityDelta": delta, "reasonCode": "DAMAGE", "balanceId": 42,
            "intendedCall": {"method": "POST", "path": "/api/v1/adjustments", "body": {"balanceId": 42, "quantityDelta": delta, "reasonCode": "DAMAGE"}}}


TARGET = {"purchase-order.create": "purchase-order-service", "order.hold.place": "order-management-service",
          "inventory.adjustment.create": "inventory-service", "inventory.variance.decide": "inventory-service",
          "inventory.count.create": "inventory-service", "warehouse.wave.release": "warehouse-outbound-service"}


def var_payload(decision: str = "ACCEPT", variance: int = -5, path: str | None = None) -> dict:
    return {"varianceId": 71, "decision": decision, "planNumber": "CNT-1", "facility": "DC1", "item": "ITEM-1", "location": "A-01", "variance": variance,
            "intendedCall": {"method": "POST", "path": path or f"/api/v1/count-variances/71/{'accept' if decision == 'ACCEPT' else 'reject'}",
                             "body": {"comment": "ok"}}}


def created(command: str, payload: dict, tenant: str = ACME, hash_hex: str | None = None, target: str | None = None, ttl_hours: int = 72,
            agent: str = "scm-agent-acme-buyer") -> tuple[str, str, bytes]:
    """A ProposalCreated event as mcp-gateway publishes it. Returns (proposalId, approvalId, raw)."""
    proposal, approval = str(uuid.uuid4()), str(uuid.uuid4())
    target = target or TARGET[command]
    h = hash_hex or action_hash(command, target, tenant, payload).hex()
    now = now_utc()
    e = {"eventId": str(uuid.uuid4()), "eventType": "ProposalCreated", "schemaVersion": 1, "tenantId": tenant, "aggregateType": "BusinessCommand",
         "aggregateId": 1, "aggregateVersion": 0, "occurredAt": iso(now), "source": "mcp-gateway",
         "metadata": {"actorType": "AI_AGENT", "actorSubject": "sub-" + agent, "actorClientId": agent, "correlationId": "corr-" + proposal[:8]},
         "payload": {"action": "proposal.create", "key": proposal, "status": "PENDING_APPROVAL", "commandType": command, "targetService": target,
                     "summary": f"{command} test", "rationale": "Because the test says so", "payload": payload, "approvalId": approval,
                     "actionHash": h, "expiresAt": iso(now + timedelta(hours=ttl_hours)), "invocationId": str(uuid.uuid4()),
                     "agentClientId": agent, "agentRunId": str(uuid.uuid4())}}
    return proposal, approval, json.dumps(e).encode()


def closed(event_type: str, proposal: str, tenant: str = ACME) -> bytes:
    return json.dumps({"eventId": str(uuid.uuid4()), "eventType": event_type, "tenantId": tenant, "aggregateType": "BusinessCommand",
                       "metadata": {"actorType": "USER", "actorSubject": "op", "actorClientId": "scm-mcp-gateway-web"},
                       "payload": {"key": proposal, "status": "WITHDRAWN", "note": "no longer needed"}}).encode()


def submit(env, command: str, payload: dict, **kw) -> dict:
    proposal, approval, raw = created(command, payload, **kw)
    out = apply_gateway_event(env["db"], env["settings"], raw)
    assert "PENDING" in out or "INVALID" in out or "EXPIRED" in out, out
    return env["q"].request(kw.get("tenant", ACME), approval)


def sql(env, statement: str, args=None) -> None:
    with env["db"].tx() as cur:
        cur.execute(statement, args)


def events(env, approval: str) -> list[str]:
    rows = env["db"].all("SELECT o.event_type FROM outbox_event o JOIN approval_request r ON r.tenant_id = o.tenant_id AND r.id = o.aggregate_id "
                         "WHERE o.aggregate_type = 'ApprovalRequest' AND r.request_uuid = %s ORDER BY o.aggregate_version",
                         (uuid.UUID(approval).bytes,))
    return [r["event_type"] for r in rows]


def decide(env, r: dict, actor: Actor, decision: str = "APPROVE", note: str | None = None, hash_hex: str | None = None) -> dict:
    return env["inbox"].decide(ACME, r["approvalId"], actor, "token-of-" + actor.display, decision, note, hash_hex or r["actionHash"], "corr-1")


# --------------------------------------------------------------------------------------------------------------- tests

def test_action_hash_matches_mcp_gateway():
    """Computed with mcp-gateway's own code (outbox.canonical + sha256) for the same action."""
    assert action_hash("order.hold.place", "order-management-service", ACME, {
        "orderNumber": "SO-1", "holdType": "MANUAL", "reason": "Prüfung",
        "intendedCall": {"method": "POST", "path": "/api/v1/orders/SO-1/holds",
                         "body": {"holdType": "MANUAL", "reasonCode": "AGENT-REVIEW", "comment": "Prüfung"}}}).hex() \
        == "369d7bce3168eeccbd628c437d11f219146e6d7d6a76d03bfdb4cd81d30b8d9f"


def test_defaults_are_provisioned_once(env):
    pols = env["q"].policies(ACME)
    assert [p["code"] for p in pols] == ["ADJ-STANDARD", "ADJ-LARGE", "COUNT-STANDARD", "VAR-STANDARD", "VAR-LARGE", "BACKORDER-STANDARD", "HOLD-STANDARD",
                                         "PO-STANDARD", "PO-LARGE", "WAVE-STANDARD"]
    large = next(p for p in pols if p["code"] == "PO-LARGE")
    assert [(s["name"], s["roles"], s["quorum"]) for s in large["stages"]] == [
        ("Buyer", ["procurement-buyer", "procurement-manager"], 1), ("Procurement manager", ["procurement-manager"], 1)]
    provision_all(env["db"])
    assert len(env["q"].policies(ACME)) == 10 and len(env["q"].policies(GLOBEX)) == 10


def test_intake_is_idempotent_and_picks_the_policy_by_size(env):
    proposal, approval, raw = created("purchase-order.create", po_payload(100))
    assert "PENDING under PO-STANDARD v1" in apply_gateway_event(env["db"], env["settings"], raw)
    assert apply_gateway_event(env["db"], env["settings"], raw) == "duplicate"
    again = json.loads(raw)
    again["eventId"] = str(uuid.uuid4())
    assert apply_gateway_event(env["db"], env["settings"], json.dumps(again)).endswith("already in the inbox")
    r = env["q"].request(ACME, approval)
    assert r["status"] == "PENDING" and r["policy"]["code"] == "PO-STANDARD" and r["magnitude"] == 100
    assert r["currentStage"]["sequenceNo"] == 1 and r["currentStage"]["of"] == 1
    assert {"type": "SUPPLIER", "ref": "SUP-1"} in r["scopes"] and r["impacts"][0]["impact"] == "ORDER_QUANTITY"
    assert events(env, approval) == ["ApprovalRequestCreated"]
    big = submit(env, "purchase-order.create", po_payload(1500))
    assert big["policy"]["code"] == "PO-LARGE" and big["currentStage"]["of"] == 2
    assert apply_gateway_event(env["db"], env["settings"], b"not json") == "ignored: not JSON"
    other = json.loads(created("purchase-order.create", po_payload())[2])
    other["eventType"] = "ToolCallSucceeded"
    assert apply_gateway_event(env["db"], env["settings"], json.dumps(other)).startswith("ignored")


def test_a_tampered_or_unsupported_proposal_is_invalid(env):
    tampered = submit(env, "order.hold.place", hold_payload("SO-9"), hash_hex="00" * 32)
    assert tampered["status"] == "INVALID" and tampered["currentStage"] is None
    assert tampered["exceptions"][0]["reason"] == "ACTION_HASH_MISMATCH"
    sneaky = hold_payload("SO-9")
    sneaky["intendedCall"]["path"] = "/api/v1/orders/SO-9/cancel"
    bad = submit(env, "order.hold.place", sneaky)
    assert bad["status"] == "INVALID" and [x["reason"] for x in bad["exceptions"]] == ["UNSUPPORTED_ACTION"]
    with pytest.raises(InboxError) as e:
        decide(env, bad, ORDERS)
    assert e.value.code == "REQUEST_NOT_PENDING"
    _, _, raw = created("supplier.delete", {"x": 1}, target="supplier-service")
    assert apply_gateway_event(env["db"], env["settings"], raw).startswith("ignored: unsupported command type")


def test_buyer_approves_and_the_purchase_order_is_created_as_the_buyer(env):
    r = submit(env, "purchase-order.create", po_payload(120))
    env["domain"].routes[("POST", "/api/v1/purchase-orders")] = [(201, {"poNumber": "PO-1001", "status": "DRAFT", "version": 0})]
    env["exchanger"].calls.clear()
    seen = len(env["domain"].seen)
    out = decide(env, r, BUYER, note="Fits the forecast")
    assert out["status"] == "EXECUTED" and out["resultRef"] == "purchase order PO-1001 (DRAFT)"
    assert out["resultUrl"].endswith("/ui/orders/PO-1001")
    assert env["exchanger"].calls == [("token-of-acme.buyer", "scm-purchase-order-service")]
    call = env["domain"].seen[seen]
    after = env["q"].request(ACME, r["approvalId"])
    assert call.headers["Authorization"] == "Bearer exchanged-for-scm-purchase-order-service"
    assert call.headers["Idempotency-Key"] == after["grant"]["idempotencyKey"] and call.headers["X-Source-System"] == "AI-APPROVAL-INBOX"
    assert json.loads(call.content) == po_payload(120)["intendedCall"]["body"]
    assert after["status"] == "EXECUTED" and after["executedBy"] == "acme.buyer" and after["grant"]["consumedAt"]
    assert after["stages"][0]["decisions"][0]["by"] == "acme.buyer" and after["stages"][0]["decisions"][0]["actionHash"] == r["actionHash"]
    assert after["links"]["result"].endswith("/ui/orders/PO-1001")
    assert events(env, r["approvalId"]) == ["ApprovalRequestCreated", "ApprovalRequestApproved", "ApprovalActionExecuted"]
    with pytest.raises(InboxError) as e:
        env["inbox"].retry(ACME, r["approvalId"], BUYER, "t", "c")
    assert e.value.code == "NOT_RETRYABLE"


def test_only_the_stage_roles_decide_and_only_on_the_shown_hash(env):
    r = submit(env, "purchase-order.create", po_payload(10))
    with pytest.raises(InboxError) as e:
        decide(env, r, ORDERS)
    assert e.value.status == 403 and e.value.code == "NOT_AN_APPROVER"
    with pytest.raises(InboxError) as e:
        decide(env, r, BUYER, hash_hex="ab" * 32)
    assert e.value.code == "ACTION_CHANGED"
    with pytest.raises(InboxError) as e:
        decide(env, r, BUYER, decision="REJECT", note="short")
    assert e.value.code == "VALIDATION_FAILED"
    assert env["q"].request(ACME, r["approvalId"])["status"] == "PENDING"


def test_two_stages_need_two_different_people(env):
    r = submit(env, "purchase-order.create", po_payload(2000))
    env["domain"].routes[("POST", "/api/v1/purchase-orders")] = [(201, {"poNumber": "PO-2000", "status": "DRAFT"})]
    q = env["q"]
    assert r["approvalId"] in [x["approvalId"] for x in q.requests(ACME, queue_for=(PROC.subject, set(PROC.roles)))["content"]]
    assert decide(env, r, PROC)["status"] == "PENDING"
    mid = q.request(ACME, r["approvalId"])
    assert mid["currentStage"]["sequenceNo"] == 2 and [s["status"] for s in mid["stages"]] == ["APPROVED", "OPEN"]
    assert r["approvalId"] not in [x["approvalId"] for x in q.requests(ACME, queue_for=(PROC.subject, set(PROC.roles)))["content"]]
    assert r["approvalId"] in [x["approvalId"] for x in q.requests(ACME, queue_for=(PROC2.subject, set(PROC2.roles)))["content"]]
    assert r["approvalId"] not in [x["approvalId"] for x in q.requests(ACME, queue_for=(BUYER.subject, set(BUYER.roles)))["content"]]
    with pytest.raises(InboxError) as e:
        decide(env, mid, PROC)
    assert e.value.code == "ALREADY_DECIDED"
    with pytest.raises(InboxError) as e:
        decide(env, mid, BUYER2)
    assert e.value.code == "NOT_AN_APPROVER"
    out = decide(env, mid, PROC2)
    assert out["status"] == "EXECUTED"
    assert events(env, r["approvalId"]) == ["ApprovalRequestCreated", "ApprovalStageCompleted", "ApprovalRequestApproved", "ApprovalActionExecuted"]


def test_quorum_of_two_waits_for_the_second_approval(env):
    env["inbox"].edit_policy(ACME, "HOLD-STANDARD", {"name": "Order hold, two people", "riskTier": "STANDARD", "minMagnitude": 0,
                                                     "timeoutSeconds": 86400, "stages": [{"name": "Order desk", "roles": ["order-manager", "finance-analyst"],
                                                                                          "quorum": 2}]}, GOVERNOR, "c")
    r = submit(env, "order.hold.place", hold_payload("SO-Q"))
    assert r["policy"]["version"] == 2
    env["domain"].routes[("POST", "/api/v1/orders/SO-Q/holds")] = [(201, {"orderNumber": "SO-Q", "onHold": True})]
    assert decide(env, r, ORDERS)["status"] == "PENDING"
    assert events(env, r["approvalId"])[-1] == "ApprovalDecisionRecorded"
    out = decide(env, r, person("acme.finance", "finance-analyst"))
    assert out["status"] == "EXECUTED" and out["resultRef"] == "MANUAL hold on sales order SO-Q"
    hold = env["q"].request(ACME, r["approvalId"])
    assert [d["by"] for d in hold["stages"][0]["decisions"]] == ["acme.orders", "acme.finance"]
    env["inbox"].edit_policy(ACME, "HOLD-STANDARD", {"name": "Order hold", "minMagnitude": 0, "timeoutSeconds": 3 * 86400,
                                                     "stages": [{"name": "Order desk", "roles": "order-manager finance-analyst", "quorum": 1}]}, GOVERNOR, "c")


def test_a_rejection_ends_the_request(env):
    r = submit(env, "order.hold.place", hold_payload("SO-R"))
    seen = len(env["domain"].seen)
    assert decide(env, r, ORDERS, "REJECT", "The customer already paid")["status"] == "REJECTED"
    assert len(env["domain"].seen) == seen
    with pytest.raises(InboxError) as e:
        decide(env, r, person("acme.finance", "finance-analyst"))
    assert e.value.code == "REQUEST_NOT_PENDING"
    after = env["q"].request(ACME, r["approvalId"])
    assert after["grant"] is None and after["stages"][0]["status"] == "REJECTED"
    ev = env["db"].one("SELECT payload FROM outbox_event WHERE event_type = 'ApprovalRequestRejected' ORDER BY occurred_at DESC LIMIT 1")
    p = json.loads(ev["payload"])
    assert p["payload"]["proposalId"] == after["proposalId"] and p["payload"]["note"] == "The customer already paid"
    env_ = audit_envelope(p, env["settings"])
    assert env_["category"] == "AI" and env_["ai"]["approvalStatus"] == "REJECTED" and env_["ai"]["approvalId"] == r["approvalId"]


def test_a_refused_execution_can_be_retried_with_the_same_key(env):
    r = submit(env, "inventory.adjustment.create", adj_payload(-5))
    assert r["policy"]["code"] == "ADJ-STANDARD"
    env["domain"].routes[("POST", "/api/v1/adjustments")] = [(403, {"errorCode": "FORBIDDEN", "detail": "needs SUPERVISE"}),
                                                             (201, {"adjustmentNumber": "ADJ-77", "status": "REQUESTED"})]
    out = decide(env, r, CONTROLLER)
    assert out["status"] == "EXECUTION_FAILED" and out["reason"] == "DOMAIN_REFUSED" and out["httpStatus"] == 403
    failed = env["q"].request(ACME, r["approvalId"])
    assert failed["exceptions"][-1]["detail"] == "FORBIDDEN: needs SUPERVISE" and failed["grant"]["consumedAt"] is None
    with pytest.raises(InboxError) as e:
        env["inbox"].retry(ACME, r["approvalId"], ORDERS, "t", "c")
    assert e.value.code == "NOT_AN_APPROVER"
    first_key = env["domain"].seen[-1].headers["Idempotency-Key"]
    out = env["inbox"].retry(ACME, r["approvalId"], MANAGER, "token-of-acme.manager", "c")
    assert out["status"] == "EXECUTED" and out["resultRef"] == "adjustment request ADJ-77 (REQUESTED)"
    assert env["domain"].seen[-1].headers["Idempotency-Key"] == first_key
    done = env["q"].request(ACME, r["approvalId"])
    assert done["executedBy"] == "acme.manager" and done["exceptions"][-1]["status"] == "RESOLVED"
    assert events(env, r["approvalId"])[-3:] == ["ApprovalRequestApproved", "ApprovalActionFailed", "ApprovalActionExecuted"]


def test_count_differences_and_counts(env):
    r = submit(env, "inventory.variance.decide", var_payload())
    assert r["policy"]["code"] == "VAR-STANDARD" and float(r["magnitude"]) == 5
    env["domain"].routes[("POST", "/api/v1/count-variances/71/accept")] = [
        (200, {"planNumber": "CNT-1", "taskList": [{"observations": [{"varianceId": 70}, {"varianceId": 71, "adjustmentNumber": "ADJ-5"}]}]})]
    assert decide(env, r, CONTROLLER)["resultRef"] == "adjustment request ADJ-5 (PENDING_APPROVAL)"
    env["domain"].routes[("POST", "/api/v1/count-variances/71/reject")] = [(200, {"planNumber": "CNT-1", "taskList": []})]
    r = submit(env, "inventory.variance.decide", var_payload("RECOUNT", -900))     # a recount changes no stock: never a large one
    assert r["policy"]["code"] == "VAR-STANDARD"
    assert decide(env, r, CONTROLLER)["resultRef"] == "recount of A-01 in count CNT-1"
    large = submit(env, "inventory.variance.decide", var_payload("ACCEPT", -900))
    assert large["policy"]["code"] == "VAR-LARGE" and large["currentStage"]["of"] == 2
    bad = submit(env, "inventory.variance.decide", var_payload(path="/api/v1/adjustments/ADJ-1/approve"))
    assert bad["status"] == "INVALID"            # no proposal can reach the second person's approval
    body = {"facilityCode": "DC1", "countType": "BLIND", "locationCodes": ["A-01"], "itemCode": None}
    r = submit(env, "inventory.count.create", {"facility": "DC1", "item": None, "locations": ["A-01"],
                                               "intendedCall": {"method": "POST", "path": "/api/v1/count-plans", "body": body}})
    env["domain"].routes[("POST", "/api/v1/count-plans")] = [(201, {"planNumber": "CNT-2", "status": "PLANNED"})]
    assert decide(env, r, CONTROLLER)["resultRef"] == "count CNT-2 (PLANNED)"


def test_exchange_failure_and_missing_token_do_not_call_the_service(env):
    r = submit(env, "order.hold.place", hold_payload("SO-X"))
    env["exchanger"].fail = ExchangeError(403, "access_denied", "Client not allowed to exchange")
    seen = len(env["domain"].seen)
    try:
        out = decide(env, r, ORDERS)
    finally:
        env["exchanger"].fail = None
    assert out["status"] == "EXECUTION_FAILED" and out["reason"] == "TOKEN_EXCHANGE_FAILED" and len(env["domain"].seen) == seen
    out = env["inbox"].retry(ACME, r["approvalId"], ORDERS, None, "c")
    assert out["reason"] == "NO_APPROVER_TOKEN"


def test_a_changed_payload_is_never_executed(env):
    r = submit(env, "order.hold.place", hold_payload("SO-T"))
    sql(env, "UPDATE approval_request SET payload = JSON_SET(payload, '$.intendedCall.body.holdType', 'FRAUD') "
                      "WHERE request_uuid = %s", (uuid.UUID(r["approvalId"]).bytes,))
    seen = len(env["domain"].seen)
    out = decide(env, r, ORDERS)
    assert out["reason"] == "ACTION_HASH_MISMATCH" and len(env["domain"].seen) == seen


def test_withdraw_and_expiry_close_pending_requests(env):
    proposal, approval, raw = created("order.hold.place", hold_payload("SO-W"))
    apply_gateway_event(env["db"], env["settings"], raw)
    assert apply_gateway_event(env["db"], env["settings"], closed("ProposalWithdrawn", proposal)).endswith("PENDING -> CANCELLED")
    assert env["q"].request(ACME, approval)["status"] == "CANCELLED"
    assert "ignored" in apply_gateway_event(env["db"], env["settings"], closed("ProposalExpired", proposal))
    r = submit(env, "order.hold.place", hold_payload("SO-E"))
    sql(env, "UPDATE approval_request SET requested_at = UTC_TIMESTAMP(6) - INTERVAL 2 HOUR, expires_at = UTC_TIMESTAMP(6) - INTERVAL 1 HOUR "
                      "WHERE request_uuid = %s", (uuid.UUID(r["approvalId"]).bytes,))
    with pytest.raises(InboxError) as e:
        decide(env, r, ORDERS)
    assert e.value.code == "REQUEST_EXPIRED"
    assert env["q"].request(ACME, r["approvalId"])["status"] == "EXPIRED"
    assert expire_requests(env["db"]) == 0
    assert events(env, r["approvalId"])[-1] == "ApprovalRequestExpired"


def test_policy_edits_are_versioned_and_checked(env):
    inbox = env["inbox"]
    before = submit(env, "purchase-order.create", po_payload(600))
    assert before["policy"] == {"code": "PO-STANDARD", "version": 1, "name": "Purchase order"}
    with pytest.raises(PolicyError) as e:
        inbox.edit_policy(ACME, "PO-STANDARD", {"name": "x", "stages": [{"name": "Orders", "roles": ["order-manager"], "quorum": 9}]}, GOVERNOR, "c")
    fields = {v["field"] for v in e.value.violations}
    assert {"name", "stages[0].quorum", "stages[0].roles"} <= fields
    with pytest.raises(PolicyError) as e:
        inbox.edit_policy(ACME, "PO-STANDARD", {"name": "Purchase order", "minMagnitude": 50,
                                                "stages": [{"name": "Buyer", "roles": ["procurement-buyer"], "quorum": 1}]}, GOVERNOR, "c")
    assert e.value.code == "NO_BASE_POLICY"
    with pytest.raises(PolicyError) as e:
        inbox.edit_policy(ACME, "PO-LARGE", {"name": "Large", "minMagnitude": 0, "stages": [{"name": "Buyer", "roles": ["procurement-buyer"], "quorum": 1}]},
                          GOVERNOR, "c")
    assert e.value.code == "THRESHOLD_TAKEN"
    with pytest.raises(PolicyError) as e:
        inbox.edit_policy(ACME, "PO-LARGE", {"name": "Large", "minMagnitude": 500, "rowVersion": 99,
                                             "stages": [{"name": "Buyer", "roles": ["procurement-buyer"], "quorum": 1}]}, GOVERNOR, "c")
    assert e.value.code == "STALE_POLICY"
    v = inbox.edit_policy(ACME, "PO-LARGE", {"name": "Large purchase order (500 units or more)", "riskTier": "HIGH", "minMagnitude": 500,
                                             "timeoutSeconds": 86400, "stages": [{"name": "Buyer", "roles": "procurement-buyer procurement-manager"},
                                                                                 {"name": "Procurement manager", "roles": ["procurement-manager"]}]},
                          GOVERNOR, "c")
    assert v == 2
    pol = env["q"].policy(ACME, "PO-LARGE")
    assert pol["version"] == 2 and pol["minMagnitude"] == 500 and [x["status"] for x in pol["versions"]] == ["ACTIVE", "ARCHIVED"]
    after = submit(env, "purchase-order.create", po_payload(600))
    assert after["policy"]["code"] == "PO-LARGE" and after["policy"]["version"] == 2
    assert env["q"].request(ACME, before["approvalId"])["policy"]["version"] == 1
    ev = env["db"].one("SELECT payload FROM outbox_event WHERE event_type = 'ApprovalPolicyChanged' ORDER BY occurred_at DESC LIMIT 1")
    p = json.loads(ev["payload"])
    assert p["payload"]["before"]["minMagnitude"].startswith("1000") and p["payload"]["after"]["version"] == 2
    assert audit_envelope(p, env["settings"])["category"] == "CONFIGURATION"


def test_decisions_and_grants_cannot_be_rewritten(env):
    with pytest.raises(pymysql.err.OperationalError, match="append-only"):
        sql(env, "UPDATE approval_decision SET decision = 'APPROVE' WHERE decision = 'REJECT'")
    with pytest.raises(pymysql.err.OperationalError, match="append-only"):
        sql(env, "DELETE FROM approval_grant")
    with pytest.raises(pymysql.err.OperationalError, match="append-only"):
        sql(env, "UPDATE approval_history SET detail = 'x'")


def test_tenants_see_only_their_own_requests(env):
    r = submit(env, "order.hold.place", hold_payload("SO-G"))
    with pytest.raises(NotFound):
        env["q"].request(GLOBEX, r["approvalId"])
    with pytest.raises(InboxError) as e:
        env["inbox"].decide(GLOBEX, r["approvalId"], person("globex.orders", "order-manager", tenant=GLOBEX), "t", "APPROVE", None, r["actionHash"], "c")
    assert e.value.code == "REQUEST_NOT_FOUND"
    assert r["approvalId"] not in [x["approvalId"] for x in env["q"].requests(GLOBEX)["content"]]


def test_a_new_tenant_gets_the_default_policies(env):
    tid = str(uuid.uuid4())
    ev = {"eventId": str(uuid.uuid4()), "eventType": "TenantActivated", "aggregateType": "Tenant", "aggregateVersion": 3,
          "payload": {"tenantId": tid, "tenantCode": "INITECH", "status": "ACTIVE"}}
    assert apply_platform_event(env["db"], json.dumps(ev)) == "INITECH: None -> ACTIVE"
    assert apply_platform_event(env["db"], json.dumps(ev)) == "duplicate"
    assert len(env["q"].policies(tid)) == 10


def test_dashboard_and_metrics_add_up(env):
    d = env["q"].dashboard(ACME, ORDERS.subject, set(ORDERS.roles))
    assert d["total"] == sum(d["counts"].values()) and d["counts"]["EXECUTED"] >= 4 and d["counts"]["INVALID"] == 3
    m = {x["policy"]: x for x in env["q"].metrics(ACME, 24)}
    assert m["PO-STANDARD"]["executed"] >= 1 and m["ADJ-STANDARD"]["failed"] == 1 and m["ADJ-STANDARD"]["executed"] == 1
    for x in m.values():
        assert x["approved"] + x["rejected"] <= x["requests"]
    comment = env["inbox"].comment(ACME, d["recent"][0]["approvalId"], ORDERS, "Looked at this", "c")
    assert env["q"].request(ACME, d["recent"][0]["approvalId"])["comments"][-1]["id"] == comment["id"]


def test_a_supervisor_approves_a_wave_and_a_stopped_release_goes_on(env):
    payload = {"facility": "DC1", "template": None, "orderCount": 2, "lineCount": 3, "units": 20, "leftWaiting": 1, "orders": [{"order": "OB-1"}, {"order": "OB-2"}],
               "intendedCall": {"method": "POST", "path": "/api/v1/waves/release", "body": {"facilityCode": "DC1", "outboundNumbers": ["OB-1", "OB-2"]}}}
    r = submit(env, "warehouse.wave.release", payload, agent="scm-agent-acme-wave-planner")
    assert r["policy"]["code"] == "WAVE-STANDARD" and r["magnitude"] == 2 and {"type": "OUTBOUND_ORDER", "ref": "OB-2"} in r["scopes"]
    with pytest.raises(InboxError) as e:
        decide(env, r, ORDERS)
    assert e.value.code == "NOT_AN_APPROVER"
    path = ("POST", "/api/v1/waves/release")
    env["domain"].routes[path] = [(503, {"errorCode": "REMOTE_UNAVAILABLE", "detail": "inventory-service cannot be reached"}),
                                  (200, {"waveNumber": "WV-1", "status": "RELEASED", "orderCounts": {"RELEASED": 1, "REFUSED": 1}})]
    supervisor = person("acme.supervisor", "warehouse-supervisor")
    seen = len(env["domain"].seen)
    out = decide(env, r, supervisor)
    assert out["status"] == "EXECUTION_FAILED"
    out = env["inbox"].retry(ACME, r["approvalId"], MANAGER, "token", "corr-2")
    assert out["status"] == "EXECUTED" and out["resultRef"] == "wave WV-1 (RELEASED): 1 of 2 orders to picking, 1 refused"
    keys = {x.headers["Idempotency-Key"] for x in env["domain"].seen[seen:]}
    assert len(keys) == 1 and env["exchanger"].calls[-1][-1] == "scm-warehouse-outbound-service"
    assert env["q"].request(ACME, r["approvalId"])["links"]["result"].endswith("/ui/waves/WV-1")
    sneaky = dict(payload, intendedCall=dict(payload["intendedCall"], path="/api/v1/waves/WV-9/cancel"))
    assert submit(env, "warehouse.wave.release", sneaky)["status"] == "INVALID"
