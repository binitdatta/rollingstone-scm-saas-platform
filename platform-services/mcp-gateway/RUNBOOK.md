# mcp-gateway - runbook

**Local stack**
- MySQL on 3306 and Keycloak on 8080 (standalone).
- Kafka in Docker (`localhost:9094`).
- platform-management-service on 7101 and audit-service on 7102 (tenant events and the audit trail).
- The services behind the tools:
  - inventory-service on 7111
  - purchase-order-service on 7112
  - order-management-service on 7114

  Without them the gateway still starts, and their tools answer `DOWNSTREAM_UNAVAILABLE`.
- Tooling:
  - Python 3.12 (`/usr/local/bin/python3.12`)
  - [uv](https://docs.astral.sh/uv/) (`~/.local/bin/uv`)

## 1. One-time: add the gateway's clients to Keycloak

New clients:
- `scm-mcp-gateway`:
  - the audience of `/mcp/*` and `/api/v1`;
  - the requester of standard token exchange (attribute `standard.token.exchange.enabled`);
  - audience mappers for the three domain services.
- `scm-mcp-gateway-web`: the UI login, for ports 7117 and 17117.
- 6 agent identities, and Quinn's (`scm-agent-acme-wave-planner`) from the ai-workers Quinn additions (client credentials, 5-minute tokens, audience `scm-mcp-gateway`, `tenant_id` on the service
  account):

  | Client | Role | Tenant | Purpose |
  |---|---|---|---|
  | `scm-agent-acme-inventory-controller` | ai-agent | ACME | |
  | `scm-agent-acme-buyer` | ai-agent | ACME | |
  | `scm-agent-acme-order-desk` | ai-agent | ACME | |
  | `scm-agent-acme-ungranted` | ai-agent | ACME | no grants: for the denial tests |
  | `scm-agent-acme-no-role` | tenant-viewer only | ACME | |
  | `scm-agent-globex-buyer` | ai-agent | GLOBEX | |

- 8 test clients `scm-test-mcp-*`, one per role used by the API tests.
- 2 people: `acme.ai.governor` (ai-governance-admin) and `acme.ai.operator` (ai-agent-operator). Their password is
  `SCM_DEMO_USER_PASSWORD`.

The secrets were generated into `infrastructure/.env` by `tools/codegen/gen-mcp-gateway-realm-additions.py`.

```bash
python3 infrastructure/keycloak/render-realm.py
```

To import:
1. Open the Keycloak admin console, realm **rollingstone-scm**.
2. Go to **Realm settings** → **Action** → **Partial import**.
3. Browse to `infrastructure/keycloak/generated/rollingstone-scm-mcp-gateway-additions.json`.
4. Set *If a resource exists* to **Skip**, then click **Import**.

## 2. Start

```bash
tools/scm-services.sh start mcp-gateway      # creates .venv with uv on first start; log in logs/mcp-gateway.log
tools/scm-services.sh status
```

Or by hand, from the module folder:

```bash
cd platform-services/mcp-gateway && uv sync && .venv/bin/mcp-gateway
```

Use `SCM_MCP_GATEWAY_PORT=17117` for a second instance.

On start the gateway:
1. creates `scm_mcp_registry_db` if it is missing;
2. runs the migrations (table `schema_migration_history`);
3. registers the three MCP servers and 14 tools for every ACTIVE tenant (and, locally, the demo agents' grants);
4. starts the outbox relay, the tenant-sync consumer (group `mcp-gateway-tenant-sync`), the approval sync (group
   `mcp-gateway-approval-sync`, topic `scm.approval-inbox.events.v1`: proposals follow approval-inbox's decisions),
   the run sync (group `mcp-gateway-run-sync`, topic `scm.agent-runtime.events.v1`: a cancelled run's waiting proposals
   are withdrawn) and the monitors.

`GET /actuator/health` is UP once all of that is done.

Settings are environment variables. All are optional locally:

| Variable | Default |
|---|---|
| `SCM_MCP_GATEWAY_PORT` | 7117 |
| `SCM_MCP_GATEWAY_PUBLIC_URL` | `http://localhost:<port>` |
| `SCM_KEYCLOAK_ISSUER` | |
| `SCM_INVENTORY_URL` | |
| `SCM_ORDER_MANAGEMENT_URL` | |
| `SCM_PURCHASE_ORDER_URL` | |
| `SCM_KAFKA_BOOTSTRAP` | |
| `SCM_PROPOSAL_TTL_HOURS` | 72 |
| `SCM_TENANT_SYNC_ENABLED`, `SCM_OUTBOX_RELAY_ENABLED`, `SCM_MONITORS_ENABLED`, `SCM_APPROVAL_SYNC_ENABLED`, `SCM_RUN_SYNC_ENABLED` | on |
| `SCM_APPROVAL_INBOX_UI_URL` | `http://localhost:7118` (link from a proposal to its approval request) |
| `SCM_DEV_SEED` | on for the local profile |

## 3. Use it

UI: http://localhost:7117. Sign in as `acme.ai.governor` (governance), `acme.ai.operator` (withdraw), `acme.viewer`
(read only) or `platform.support` / `platform.admin` (pick a tenant with "Look at").

An agent, by hand:

```bash
set -a; . infrastructure/.env; set +a
TOKEN=$(curl -s localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token -d grant_type=client_credentials \
  -d client_id=scm-agent-acme-buyer -d client_secret="$SCM_AGENT_ACME_BUYER_SECRET" | jq -r .access_token)
curl -s localhost:7117/mcp/procurement -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -H 'Accept: application/json, text/event-stream' -H "X-Agent-Run-Id: $(uuidgen)" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"list_purchase_orders","arguments":{"size":3}}}' | jq
```

From an MCP client (an agent framework, Claude Code, the MCP Inspector):
- Server URL: `http://localhost:7117/mcp/procurement`
- Transport: Streamable HTTP
- Header: `Authorization: Bearer <agent token>`

A proposal is decided by people in approval-inbox (http://localhost:7118): see its RUNBOOK.

## 4. Tests

```bash
cd platform-services/mcp-gateway
.venv/bin/python -m pytest -q
.venv/bin/python scripts/sdk_client_check.py
cd ../../tools/api-testing
./run-mcp-gateway.sh
```

- **pytest:** unit tests plus ledger tests against the throwaway schema `scm_mcp_registry_pytest_db`, which is
  dropped at the end. It sends nothing to Kafka or Keycloak.
- **sdk_client_check.py:** uses the MCP SDK client and shows the exchanged token's claims.
- **run-mcp-gateway.sh:** the newman run, with its report in `reports/mcp-gateway.html`. Add
  `--env-var baseUrl=http://localhost:17117` for the smoke port.

The newman collection is generated by `tools/api-testing/builders/build-mcp-gateway-collection.py`. Edit the builder,
not the JSON.

## 5. UI check

```bash
python3 tools/ui-testing/crawl-mcp-gateway-ui.py                                         # every page as acme.ai.governor
python3 tools/ui-testing/crawl-mcp-gateway-ui.py --user platform.support --tenant GLOBEX
python3 tools/ui-testing/crawl-mcp-gateway-ui.py --forms                                 # policy, switch, grant, withdraw
```

`--forms` changes gateway data only: one proposal, which it withdraws, plus one grant it revokes. Policies and switches
are put back.

## 6. Troubleshooting

| Symptom | Cause |
|---|---|
| A tool answers `TOKEN_EXCHANGE_FAILED` | Keycloak refused the exchange. Check that `scm-mcp-gateway` has *Standard token exchange* enabled (Client → Advanced / Capability config), that the agent's token has audience `scm-mcp-gateway`, and that `SCM_MCP_GATEWAY_CLIENT_SECRET` matches. |
| `DENIED [NO_GRANT]` | The agent has no active grant for that tool in its tenant: grant it in the UI or with `POST /api/v1/grants`. |
| `DENIED [TENANT_NOT_ACTIVE]` | platform-management suspended the tenant (see `/ui/tenants`). |
| MCP answers 403 `insufficient_scope` | The token has no `ai-agent` role: people use the UI, not the MCP endpoints. |
| `DOWNSTREAM_UNAVAILABLE` | The domain service is down. The overview shows each server's health. |
| A proposal stays PENDING_APPROVAL after a person decided in approval-inbox | The approval sync is off or stuck: `/ui/tenants` (platform staff) shows its state, the decisions applied and the last error. Check that approval-inbox's outbox is publishing to `scm.approval-inbox.events.v1`. |
| `outbox_event` rows stay PENDING | Kafka is down or refused the topic. `last_error` on the row and the log line `Outbox relay pass failed: ...` give the reason. Rows are sent once it is fixed. |
| A start failure in the migrations | A changed `V*.sql` file (checksum mismatch). Never edit an applied migration: add a new one. |
