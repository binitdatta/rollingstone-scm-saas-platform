# approval-inbox - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102.
- mcp-gateway on 7117: where the proposals come from. It must run the code with the approval sync
  (`approvals.py`); restart it after pulling.
- The services that carry approved actions out:
  - inventory-service on 7111
  - purchase-order-service on 7112
  - order-management-service on 7114
- Tooling:
  - Python 3.12
  - [uv](https://docs.astral.sh/uv/) (`~/.local/bin/uv`)

## 1. One-time: add the inbox's clients to Keycloak

New clients:
- `scm-approval-inbox`:
  - the audience of `/api/v1` and of the UI's tokens;
  - the requester of standard token exchange;
  - audience mappers for inventory-, order-management- and purchase-order-service.
- `scm-approval-inbox-web`: the UI login, for ports 7118 and 17118.
- 12 test clients `scm-test-hitl-*`. Each has one role, `tenant_id` on its service account, and audience
  `scm-approval-inbox`:
  - platform-admin, platform-support
  - acme-buyer, acme-buyer2, acme-procurement, acme-controller, acme-manager, acme-orders
  - acme-governor, acme-viewer, acme-warehouse-associate (no inbox role)
  - globex-buyer

The people who approve are the existing demo users, with password `SCM_DEMO_USER_PASSWORD`:

| User | Role | Approves |
|---|---|---|
| `acme.buyer`, `acme.buyer2` | procurement-buyer | purchase orders, stage 1 |
| `acme.procurement`, `acme.procurement2` | procurement-manager | purchase orders, both stages |
| `acme.controller` | inventory-controller | adjustments |
| `acme.supervisor` | warehouse-supervisor | adjustments, stage 1 |
| `acme.manager` | warehouse-manager | adjustments, ADJ-LARGE stage 2 |
| `acme.orders` | order-manager | order holds |
| `acme.finance` | finance-analyst | order holds |
| `acme.ai.governor` | ai-governance-admin | changes policies |

The secrets were generated into `infrastructure/.env` by `tools/codegen/gen-approval-inbox-realm-additions.py`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-approval-inbox-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

## 2. Start

```bash
tools/scm-services.sh start approval-inbox     # creates .venv with uv on first start; log in logs/approval-inbox.log
tools/scm-services.sh status
```

Or by hand, from the module folder:

```bash
cd platform-services/approval-inbox && uv sync && .venv/bin/approval-inbox
```

Use `SCM_APPROVAL_INBOX_PORT=17118` for a second instance.

On start the inbox:
1. creates `scm_ai_hitl_db` if it is missing;
2. runs the migrations;
3. writes the default policies for every ACTIVE tenant;
4. starts the outbox relay, the proposal intake (group `approval-inbox-proposals`, topic `scm.mcp-gateway.events.v1`,
   read from the earliest offset the first time), the tenant sync (group `approval-inbox-tenant-sync`) and the monitors.

On the first start, proposals the gateway made earlier arrive too:
- Proposals made before the gateway put the request body into `intendedCall` become `INVALID` (`UNSUPPORTED_ACTION`).
- Proposals already withdrawn or expired arrive and are closed at once.

| Variable | Default |
|---|---|
| `SCM_APPROVAL_INBOX_PORT` | 7118 |
| `SCM_APPROVAL_INBOX_PUBLIC_URL` | `http://localhost:<port>` |
| `SCM_PURCHASE_ORDER_URL`, `SCM_INVENTORY_URL`, `SCM_ORDER_MANAGEMENT_URL` | 7112, 7111, 7114 |
| `SCM_MCP_GATEWAY_UI_URL` | `http://localhost:7117` (links to proposals and tool calls) |
| `SCM_APPROVAL_EXECUTION_TIMEOUT_SECONDS` | 20 |
| `SCM_PROPOSAL_INTAKE_ENABLED`, `SCM_TENANT_SYNC_ENABLED`, `SCM_OUTBOX_RELAY_ENABLED`, `SCM_MONITORS_ENABLED` | on |
| `SCM_DEV_SEED` | on for the local profile |

## 3. Use it (the demo path)

1. **An agent proposes** a purchase order at the gateway. Any MCP client works; by hand:

   ```bash
   set -a; . infrastructure/.env; set +a
   TOKEN=$(curl -s localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token -d grant_type=client_credentials \
     -d client_id=scm-agent-acme-buyer -d client_secret="$SCM_AGENT_ACME_BUYER_SECRET" | jq -r .access_token)
   curl -s localhost:7117/mcp/procurement -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -H 'Accept: application/json, text/event-stream' -H "X-Agent-Run-Id: $(uuidgen)" \
     -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"propose_purchase_order","arguments":{
          "supplier":"SUP-CANCO","facility":"DC-CHI","need_by_date":"2099-03-01",
          "lines":[{"item":"COLA-330-CAN","quantity":120,"uom":"CS24"}],
          "rationale":"Projected stock falls below the reorder point"}}}' | jq .result.structuredContent
   ```

   Contract prices for SUP-CANCO start at 100 CS24; below that, give the line a `unit_price`, or purchase-order-service
   refuses the approved order (`PRICE_REQUIRED`, shown as EXECUTION_FAILED).
2. **The buyer approves.** Open http://localhost:7118 and sign in as `acme.buyer`. The request is in **My inbox**.
   Open it, check *What would be done*, and press **Approve**.
3. **See the result.** The green box links to the new DRAFT purchase order in purchase-order-service (7112), where
   `acme.buyer` is its buyer. In the gateway UI (7117 → Proposals) the proposal is **EXECUTED**.
4. **Try two stages.** Propose 1,500 units: PO-LARGE needs `acme.buyer`, then `acme.procurement`. Order holds go to
   `acme.orders`; adjustments go to `acme.controller`.

## 4. Tests

```bash
cd platform-services/approval-inbox && .venv/bin/python -m pytest -q
cd ../../tools/api-testing && ./run-approval-inbox.sh
```

- **pytest:**
  - `test_inbox.py` runs the ledger tests on the throwaway schema `scm_ai_hitl_pytest_db`;
  - `test_web.py` exercises the API and every page through Flask's test client, on `scm_ai_hitl_pytest_web_db`;
  - both schemas are dropped at the end;
  - Keycloak and the domain services are stand-ins; nothing goes to Kafka.
- **run-approval-inbox.sh** (report in `reports/approval-inbox.html`) goes end to end with real services:
  - agents propose at the gateway, and test people decide here;
  - the created purchase orders, hold and adjustment request are checked in their services, then cleaned up;
  - for the smoke ports, add `--env-var baseUrl=http://localhost:17118 --env-var gwUrl=http://localhost:17117`.

The collection is generated by `tools/api-testing/builders/build-approval-inbox-collection.py`. Edit the builder, not
the JSON.

## 5. UI check

```bash
python3 tools/ui-testing/crawl-approval-inbox-ui.py                                        # every page as acme.buyer
python3 tools/ui-testing/crawl-approval-inbox-ui.py --user platform.support --tenant GLOBEX
python3 tools/ui-testing/crawl-approval-inbox-ui.py --forms    # approve a PO as acme.buyer, reject a hold, edit a policy
```

`--forms` creates one DRAFT purchase order as `acme.buyer` and cancels it. It also rejects one hold proposal, and
changes the timeout of HOLD-STANDARD and puts it back (two policy versions).

## 6. Troubleshooting

| Symptom | Cause |
|---|---|
| Nothing reaches the inbox | The gateway's outbox is not publishing, or intake stopped. Check `/ui/tenants` (platform staff): intake state and last error. Also check the log for `proposal-intake:` lines. |
| A request is `INVALID` | Its exception says why: `ACTION_HASH_MISMATCH` (the payload is not what the gateway hashed) or `UNSUPPORTED_ACTION` (a call its type does not allow, or an old proposal without a request body). |
| Approve answers `EXECUTION_FAILED` / `TOKEN_EXCHANGE_FAILED` | Keycloak refused the exchange. Check that `scm-approval-inbox` has *Standard token exchange* enabled and audience mappers for the target service, and that the person's token has audience `scm-approval-inbox`. A UI session older than the refresh token's life must sign in again. |
| `EXECUTION_FAILED` / `DOMAIN_REFUSED` 403 | The approver lacks the service's own permission, e.g. a policy whose last stage names a role the service doesn't accept. The policy check refuses such edits; check the person's roles. |
| `EXECUTION_FAILED` / `DOMAIN_REFUSED` 409 | The service's own rule, e.g. `HOLD_ALREADY_ACTIVE` (one active hold per type). Retry is pointless until the cause is gone. |
| `ALREADY_DECIDED` | Each person decides once per request: another person must decide the next stage. |
| The gateway's proposal stays `PENDING_APPROVAL` after a decision | The gateway runs code without the approval sync, or its consumer is stuck. Check the gateway's `/ui/tenants` (approval sync). |
| UPDATE on `approval_decision` fails with "append-only" | On purpose: decisions, grants and history are never rewritten. |
