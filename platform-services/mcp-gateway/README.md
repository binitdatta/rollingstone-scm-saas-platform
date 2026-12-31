# mcp-gateway

Phase 2, service 1: the only door AI agents use to reach the SCM services. Python 3.12, the official MCP Python SDK
(Streamable HTTP), Flask for the REST API and the UI, one process on port **7117**, database `scm_mcp_registry_db`.

```
agent (client credentials, role ai-agent, tenant_id)
   │ Bearer token, audience scm-mcp-gateway
   ▼
/mcp/inventory   /mcp/orders   /mcp/procurement          ← one MCP server per business domain
   │ 1. tenant ACTIVE? caller has ai-agent? tool switched on? active grant for this agent and tool?
   │ 2. Keycloak standard token exchange: agent token → token for the domain service (subject stays the agent)
   │ 3. GET on the service's REST API (read tools)  -or-  checks + a proposal waiting for a person (propose_* tools)
   ▼
inventory-service 7111 · order-management-service 7114 · purchase-order-service 7112 · supplier-service 7106
```

## What it does

### MCP servers and tools (`catalog.py`, `tools.py`)

| Server | Read tools | Proposal tools | Calls |
|---|---|---|---|
| `/mcp/inventory` | `get_item_availability`, `find_stock_by_facility`, `list_stock_balances`, `list_inventory_holds`, `list_inventory_transactions`, `list_count_variances`, `get_count_variance`, `get_inventory_reconciliation` | `propose_inventory_adjustment`, `propose_variance_decision`, `propose_stock_count` | inventory-service |
| `/mcp/orders` | `get_sales_order`, `list_sales_orders`, `list_backorders`, `list_fulfillment_orders` | `propose_order_hold`, `propose_backorder_plan` | order-management-service |
| `/mcp/procurement` | `get_purchase_order`, `list_purchase_orders`, `list_expected_receipts`, `find_supply_options` | `propose_purchase_order` | purchase-order-service; `find_supply_options`: supplier-service |
| `/mcp/warehouse` | `list_waiting_orders`, `list_waves`, `get_wave` | `propose_wave` | warehouse-outbound-service |

- Transport: Streamable HTTP, stateless, JSON responses.
- Each tool's input schema comes from its Python signature, with descriptions and limits: codes are patterns, page
  size is 1-50, and a proposal needs a rationale of 10 to 2000 characters.
- Annotations: `readOnlyHint` on reads, `idempotentHint` on reads only.
- Without a token, the server answers 401 with `WWW-Authenticate: Bearer resource_metadata=…`, pointing to the
  protected-resource metadata (RFC 9728) at `/.well-known/oauth-protected-resource/mcp/<server>`.
- A valid token without the `ai-agent` role gets 403 `insufficient_scope`.

### Every call (`gateway.py`)

1. **Who.** The agent is read from the verified token:
   - agent = `azp`
   - tenant = `tenant_id`
   - run = header `X-Agent-Run-Id`, or derived from the MCP session id, or a new id
   - correlation = `X-Correlation-Id`
2. **Recorded.** A `tool_request` row stores the arguments (keys that look secret are redacted, text is truncated,
   16 KB at most) and their SHA-256.
3. **Decided.** Checks run in this order: tenant ACTIVE → caller has `ai-agent` → tool, tool activation and server
   all ACTIVE → an active grant for (agent, tool).
   - Each decision is written to `authorization_check`.
   - A "no" also writes a `tool_exception` and a `ToolCallDenied` event.
   - The model receives `DENIED [NO_GRANT]: …`, `[TOOL_DISABLED]`, `[TENANT_NOT_ACTIVE]` or `[NOT_AN_AGENT]`.
4. **Token exchange.** The gateway's client `scm-mcp-gateway` exchanges the agent's token for one with the domain
   service's audience. The result is cached until 30 s before it expires.
   - The domain service sees the agent as the caller: role `ai-agent` maps to actor type `AI_AGENT`, with the
     agent's own tenant.
   - If the exchange fails, the call ends with `TOKEN_EXCHANGE_FAILED`.
5. **Read tools.** The gateway makes the GET using the tool's timeout. On a timeout, connection error or 5xx it retries
   once.
   - Each attempt gets a `tool_attempt` row and a `tool_result` row (outcome, HTTP status, size, SHA-256 of the body).
     The answer itself is never stored.
   - An answer over the tool's size limit gives `RESULT_TOO_LARGE`.
   - A 401 or 403 from the service gives `DOWNSTREAM_REFUSED`.
   - A 404, 400 or 409 is passed back to the model as the service's own `errorCode: detail`.
6. **Proposal tools.** Nothing is executed. The gateway first checks against live data:
   - `propose_inventory_adjustment`: exactly one stock balance must match. Several lots, statuses or handling units at
     the location must be narrowed with `lot`, `status` or `lpn`. The unit must be the balance's base unit. A write-off
     cannot exceed what is available (on hand minus allocated and held), which is the same rule inventory-service applies
     when the adjustment is approved. The proposal records the `balanceId` and the intended call's body.
   - `propose_order_hold`: the order must exist and not be SHIPPED, CLOSED or CANCELLED, and must not already have an
     active hold of the same type (`hold_type` CREDIT, FRAUD, CUSTOMER or MANUAL, default MANUAL; `reason_code` default
     AGENT-REVIEW).
   - `propose_backorder_plan`: the order must have an open backorder. One of four plans: reserve again, another warehouse
     (which must have free stock), ship the reserved part, or wait until a day that is not in the past.
   - `propose_purchase_order`: 1-50 lines, no item and unit twice, need-by date not in the past. purchase-order-service
     needs a whole header, so what the agent leaves out (supplier site, organization, legal entity, currency, order type)
     is taken from the supplier's latest purchase order in the tenant, with its supplier SKUs and incoterm. Without a
     line's `unit_price` the supplier's contract price applies when the order is placed. Contract prices have minimum
     quantities, so below them, or for an item without a contract price, the agent must give `unit_price`, or
     purchase-order-service refuses the approved order (`PRICE_REQUIRED`).

   Every proposal's payload ends in `intendedCall` {method, path, body}: the exact request approval-inbox will send, so
   the action hash covers the request body a person approves.

   Then it records the proposal:
   - a `business_command` row (PENDING_APPROVAL, summary, rationale, payload with the intended call);
   - an `approval_binding` row with an approval id, `expires_at` (+72 h), and the SHA-256 of exactly what would be done.

   The agent gets a receipt. With `request_key`, the same key and arguments return the first proposal; the same key
   with other arguments gives `IDEMPOTENCY_KEY_REUSED`.
7. **Finish.** The gateway records status, duration and the hourly `tool_metric`. It also writes an outbox event,
   relayed to `scm.mcp-gateway.events.v1` and, as an audit envelope in category **AI**, to `scm.audit.events.v1`.
   - The envelope's `ai` block holds agentId, executionId = run, toolName, approvalRequired, approvalId and
     approvalStatus.
   - The actor type is AI_AGENT.
   - At start-up the relay creates `scm.mcp-gateway.events.v1` (6 partitions) if it is missing, because the broker
     does not create topics on its own. A row that cannot be sent is retried with back-off, and the other rows go on.

`authorization_check`, `tool_result` and `approval_binding` are append-only: database triggers refuse UPDATE and DELETE.

### Registry (`registry.py`)

Every ACTIVE tenant gets the four servers, at start-up and when platform-management announces it ACTIVE.

- Each server is written as `mcp_server` → `server_version` (manifest hash) → `server_endpoint` (URL, audience,
  `keycloak-token-exchange:<audience>`).
- Each tool is written as `tool_definition` → `tool_version` (input schema, schema hash) → `tool_permission` +
  `tool_policy`, plus an `active_tool` row.
- A new version is created only when a schema or the tool list changes. A tool removed from the code is ARCHIVED.

### Tenants (`background.py`)

`TenantCreated / Activated / Suspended / Resumed / Decommissioned / …` from `scm.platform.events.v1` update
`tenant_registry`.
- Each event is applied once (`inbox_event`); events with an older version are ignored.
- Status mapping: SUSPENDED → calls denied. DECOMMISSIONED → OFFBOARDED.
- Monitors run every 30 s:
  - domain-service health is written to `server_health` when it changes;
  - pending proposals past their window become EXPIRED.

### Approval sync (`approvals.py`, `background.py`)

approval-inbox (7118) turns each proposal into an approval request and publishes the outcome on
`scm.approval-inbox.events.v1`. The gateway consumes that topic (group `mcp-gateway-approval-sync`) so the proposal, and
the agent that made it, sees what became of it:

| Inbox event | Proposal |
|---|---|
| `ApprovalRequestApproved` | PENDING_APPROVAL → APPROVED |
| `ApprovalRequestRejected` | PENDING_APPROVAL → REJECTED |
| `ApprovalActionExecuted` | → EXECUTED; the decision note says what the domain service created (e.g. the purchase order number) |
| `ApprovalActionFailed` | → FAILED; the approver may retry in the inbox |

- Each event is applied once (`inbox_event`).
- An outcome that no longer fits is recorded in `business_audit` and otherwise ignored. That happens when the proposal
  was withdrawn or expired here before the decision arrived.
- The proposal page links to its request in the inbox. Switch the sync off with `SCM_APPROVAL_SYNC_ENABLED=false`.
- When an agent run is cancelled, its proposals that still wait are withdrawn (topic `scm.agent-runtime.events.v1`, group
  `mcp-gateway-run-sync`, off with `SCM_RUN_SYNC_ENABLED=false`), and the inbox cancels the requests. Proposals a person
  already decided stay as decided.

### Governance (`governance.py`, REST + UI)

Grants, revokes, tool policies (timeout 1-60 s, answer size 1 KB-1 MB) and switching a tool off or on for the
whole tenant.
- Each change is written with its `business_audit` row and an ADMINISTRATION or CONFIGURATION audit event.
- `rowVersion` gives optimistic locking (409 `STALE_VERSION`).
- Approval cannot be switched off: it is fixed by the effect, and PROPOSAL tools always need a person.

## Roles

| Role | MCP tools | REST / UI |
|---|---|---|
| `ai-agent` (agent clients only) | call the tools it is granted | - |
| `ai-governance-admin`, `tenant-admin` | - | read; grant/revoke, policies, tools on/off; withdraw proposals |
| `ai-agent-operator` | - | read; withdraw proposals |
| `tenant-viewer`, `auditor` | - | read |
| `platform-admin` | - | any tenant (`X-Tenant-Id` / "Look at"), may change |
| `platform-support` | - | any tenant, read only |

## API (`/api/v1`, bearer token with audience `scm-mcp-gateway`)

- `GET /me`
- `GET /tenants` (staff)
- `GET /dashboard`
- `GET /servers`
- `GET /servers/{code}`
- `GET /servers/{code}/tools`
- `GET /servers/{code}/tools/{tool}`
- `PUT /servers/{code}/tools/{tool}/policy`
- `POST /servers/{code}/tools/{tool}/disable`
- `POST /servers/{code}/tools/{tool}/enable`
- `GET|POST /grants`
- `GET /grants/{id}`
- `POST /grants/{id}/revoke`
- `GET /agents`
- `GET /tool-calls?status,agent,server,tool`
- `GET /tool-calls/{invocationId}`
- `GET /proposals?status,agent`
- `GET /proposals/{id}`
- `POST /proposals/{id}/withdraw`
- `GET /metrics?hours`
- Public: `GET /actuator/health`, `/actuator/info`

Errors are RFC 9457 `application/problem+json` with `errorCode`, `correlationId` and `violations`. Pages have the
shape `{content, page, size, totalElements, totalPages}`, like the Java services.

## POC shortcuts (documented on purpose)

- **No execution of proposals.** Approving or rejecting belongs to the human-in-the-loop inbox, which comes later in
  Phase 2. That service will check the action hash, call the domain service and set APPROVED, REJECTED or EXECUTED.
  The statuses already exist in `business_command`.
- **Policy values.** Policies are the gateway's own (timeout, size, approval by effect). `policy_ref` is 0 until
  `scm_ai_governance_db` holds tenant policies.
- **UI sessions.** Sessions are kept in memory, so a restart signs people out. A production deployment would use a
  shared store.
- **Local MySQL connection.** As with the Java services, local MySQL connections are encrypted without certificate
  checks.
- **Dev grants.** The dev seed (local profile) grants the demo agents their tools once per tenant. A revoked grant is
  never given back.

## Code map

| File | Role |
|---|---|
| `main.py` | process: ASGI root dispatcher, start-up (migrations, catalog, threads), uvicorn |
| `tools.py` | the 19 tools (signatures = input schemas) and their grounding checks |
| `gateway.py` | authorization, token exchange, attempts, results, proposals, decisions |
| `catalog.py` | servers, tools, effects, permissions, dev grants |
| `registry.py` | registry rows per tenant, versions, grants lookup |
| `background.py` | tenant sync consumer, health and expiry monitors |
| `outbox.py` | outbox rows, audit envelope, Kafka relay |
| `api.py`, `governance.py`, `queries.py` | REST API, changes, read models |
| `ui.py`, `templates/`, `static/` | UI with OIDC login (code + PKCE) |
| `security.py`, `downstream.py`, `db.py`, `migrations.py`, `config.py` | JWT, Keycloak/HTTP clients, MySQL pool, Flyway-style migrations, settings |
| `db/migration/V*.sql`, `db/seed-dev/R__*.sql` | schema (from `database/scm_mcp_registry_db.sql`), triggers, dev tenants |
| `tests/` | unit tests and ledger tests against a throwaway MySQL schema |
| `scripts/sdk_client_check.py` | the gateway through the official MCP SDK client, plus what the token exchange produces |
