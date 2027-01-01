# Code generators used to build purchase-order-service, inbound-service, order-management-service and later services

Kept as starting points for the next services. Copy one, change the spec at
its top, run it once, then review and commit what it wrote. Python standard library only.

The service code is the source of truth now: re-running a generator overwrites hand edits made since.

## purchase-order-service (7112)

| Script | Writes | Run |
|---|---|---|
| `gen-purchase-order-entities.py` | the JPA entities and their repositories (one class per table, `GovernedEntity` base, column types that pass Hibernate `ddl-auto: validate`) | `python3 tools/codegen/gen-purchase-order-entities.py platform-services/purchase-order-service` |
| `gen-purchase-order-realm-additions.py` | `infrastructure/keycloak/realm/rollingstone-scm-purchase-order-additions.json` (service, web and `scm-test-po-*` clients, demo users) from the inventory additions, and appends any missing client secrets to `infrastructure/.env` (random, never printed) | `python3 tools/codegen/gen-purchase-order-realm-additions.py`, then `python3 infrastructure/keycloak/render-realm.py` |
| `gen-purchase-order-dev-seed.py` | `db/seed-dev/R__dev_tenants.sql` (order types from the template, demo orders; the issued one with a revision hashed over canonical JSON) | `python3 tools/codegen/gen-purchase-order-dev-seed.py <path to R__dev_tenants.sql>` |

## inbound-service (7113)

Run in this order on a fresh copy of the service. The schema-edits, migrations, entities and trusted-path scripts were
checked on 2026-12-21 in a scratch copy of the repository: run on the inputs as they were before inbound-service
(commit d0edb88), each reproduces the committed files of 2242031. The realm script was not re-run (it would add secrets
to `.env`).

| Script | Writes | Run |
|---|---|---|
| `gen-inbound-schema-edits.py` | edits `database/scm_inbound_db.sql` and `database/scm_asn_db.sql` in place: codes kept as references, command-log retry columns, the governed `inbound_order_type`, putaway work number and balance reference. **Run once, on the original schemas**: it asserts on the text it changes | `python3 tools/codegen/gen-inbound-schema-edits.py` |
| `gen-inbound-migrations.py` | the Flyway files of both databases: `db/migration/V1` (= `database/scm_inbound_db.sql`), `V2` template order types, `V3` append-only receipt history; `db/asn/V1` (= `database/scm_asn_db.sql`), `V2` append-only ASN history and receipt projection | `python3 tools/codegen/gen-inbound-migrations.py` |
| `gen-inbound-entities.py` | the 21 JPA entities and repositories: package `asn` (`@Table(catalog = "scm_asn_db")`) and `receiving`, plus `model/InboundOrderType`. Reuses the helpers of `gen-purchase-order-entities.py` (`PO_GEN=<path>` to use another copy) | `python3 tools/codegen/gen-inbound-entities.py platform-services/inbound-service` |
| `gen-inbound-realm-additions.py` | `infrastructure/keycloak/realm/rollingstone-scm-inbound-additions.json` (realm role `scm-integration`, service, web and `scm-test-inb-*` clients) from the inventory additions, and any missing secrets into `infrastructure/.env` (never printed) | `python3 tools/codegen/gen-inbound-realm-additions.py`, then `python3 infrastructure/keycloak/render-realm.py` |
| `patch-trusted-service-path.py` | adds the trusted service path to a signed-off service: role `SCM_INTEGRATION` (also in `Roles.WRITERS`), `Actor.isIntegration()`, `CurrentActor` (recognises the client by `client_id`, adds `X-On-Behalf-Of` to the audit name), `TenantContext.operate(tenant, permission, operation)` with an allowlist, `CommandRunner`, and a unit test | `python3 tools/codegen/patch-trusted-service-path.py <service dir> <package> <PERMISSION> <op1,op2,...>` |

`patch-trusted-service-path.py` examples, as used for inbound:

```bash
python3 tools/codegen/patch-trusted-service-path.py platform-services/inventory-service inventory HANDLE_STOCK receive,move,move-confirm:,move-unit:
python3 tools/codegen/patch-trusted-service-path.py platform-services/purchase-order-service purchaseorder RECEIVE po.receipt
```

An operation ending in `:` is a prefix (the command carries a record number). The patch applies **once per service**: on
a service that already has the trusted path (inventory, purchase-order), add operations to `INTEGRATION_OPERATIONS` in
its `tenant/TenantContext` by hand. Its comments name inbound-service as the caller; reword them for another caller.

Not reproduced by the scripts: `V4__stock_units.sql` and its two columns in `database/scm_inbound_db.sql` were written
by hand after the newman run (inventory keeps stock in the base unit). The entities generator already includes them.

## order-management-service (7114)

Run in this order. Checked on 2026-12-21 in a scratch copy of the repository: on the files as they are now, the
schema-edits script finds its own edits and changes nothing, and the migrations and entities scripts reproduce the
service's files exactly. The realm script was not re-run (it would add secrets to `.env`).

| Script | Writes | Run |
|---|---|---|
| `gen-order-management-schema-edits.py` | edits `database/scm_order_management_db.sql` in place: codes kept as references, a ship-from facility per delivery group (and a default one per sales channel), reservations standing on inventory's allocations, the command log to inventory (ALLOCATE / RELEASE / ISSUE). **Run once, on the original schema**: it asserts on the text it changes | `python3 tools/codegen/gen-order-management-schema-edits.py` |
| `gen-order-management-migrations.py` | `db/migration/V1` (= `database/scm_order_management_db.sql`), `V2` template sales channels, `V3` append-only history, and `db/seed-dev/R__dev_tenants.sql` | `python3 tools/codegen/gen-order-management-migrations.py` |
| `gen-order-management-entities.py` | the JPA entities and repositories of package `order` (orders to fulfillment and the command log). Reuses the helpers of `gen-purchase-order-entities.py` (`PO_GEN=<path>` to use another copy); `model/SalesChannel` is written by hand | `python3 tools/codegen/gen-order-management-entities.py platform-services/order-management-service` |
| `gen-order-management-realm-additions.py` | `infrastructure/keycloak/realm/rollingstone-scm-order-management-additions.json` (service, web and `scm-test-om-*` clients, person `acme.agent`) from the inventory additions, and any missing secrets into `infrastructure/.env` (never printed) | `python3 tools/codegen/gen-order-management-realm-additions.py`, then `python3 infrastructure/keycloak/render-realm.py` |

inventory-service already had the trusted service path, so `allocate`, `release:` and `issue:` were added by hand to
`INTEGRATION_OPERATIONS` (and `ALLOCATE` to `INTEGRATION_PERMISSIONS`) in its `tenant/TenantContext`.

**Transportation** (`scm_transportation_execution_db`, in shipping-service): `gen-transportation.py` edits `database/scm_transportation_execution_db.sql`
once, and writes `db/transport` V1 and V2 and the entities of package `transport`. Run it again after `git checkout` of that file:
`python3 tools/codegen/gen-transportation.py`.

**Returns** (`scm_returns_db`, same service): `gen-returns.py` edits `database/scm_returns_db.sql` once, and writes `db/returns` V1 to V4 and the
entities of package `returns`. Run it again after `git checkout database/scm_returns_db.sql`: `python3 tools/codegen/gen-returns.py`.

## warehouse-outbound-service (7115)

Run in this order. Checked on 2026-12-21 in a scratch copy of the repository: on the files as they are now, the
schema-edits script finds its own edits and changes nothing, and the migrations and entities scripts reproduce the
service's files exactly. The realm script was not re-run (it would add secrets to `.env`).

| Script | Writes | Run |
|---|---|---|
| `gen-warehouse-outbound-schema-edits.py` | edits `database/scm_warehouse_outbound_order_db.sql` and `database/scm_picking_db.sql` in place: codes kept as references, outbound orders built from order-management's released fulfillment orders (hand-off command id, order line numbers, allocation keys, order and base unit), picked / short quantities, pick lines on one reserved inventory balance, the command log to inventory (ISSUE at pick, RELEASE for short picks and cancellations). **Run once, on the original schemas**: it asserts on the text it changes | `python3 tools/codegen/gen-warehouse-outbound-schema-edits.py` |
| `gen-warehouse-outbound-migrations.py` | `db/migration` V1-V3 (= `database/scm_warehouse_outbound_order_db.sql`, platform template, append-only history), `db/picking` V1-V3 (= `database/scm_picking_db.sql`, the template pick strategy DISCRETE, append-only history), and `db/seed-dev/R__dev_tenants.sql` | `python3 tools/codegen/gen-warehouse-outbound-migrations.py` |
| `gen-warehouse-outbound-entities.py` | the JPA entities and repositories of packages `outbound` and `picking` (the latter mapped with catalog `scm_picking_db`). Reuses the helpers of `gen-purchase-order-entities.py`; `model/PickStrategy` is written by hand | `python3 tools/codegen/gen-warehouse-outbound-entities.py platform-services/warehouse-outbound-service` |
| `gen-warehouse-outbound-realm-additions.py` | `infrastructure/keycloak/realm/rollingstone-scm-warehouse-outbound-additions.json` (service, web and 14 `scm-test-wo-*` clients, person `acme.picker2`) from the order-management additions, and any missing secrets into `infrastructure/.env` (never printed) | `python3 tools/codegen/gen-warehouse-outbound-realm-additions.py`, then `python3 infrastructure/keycloak/render-realm.py` |

Written by hand in other services for this one: inventory's `release` takes an optional `balanceId` (a short pick gives
back that balance only); order-management's `FulfillmentReleased` carries owner, customer, channel, promise, ship-to and
base units, its stand-in shipment is gone, and `engine/OutboundEvents` follows this service's events.

## shipping-service (7116)

Run in this order. Checked on 2026-12-21 in a scratch copy of the repository: the schema-edits script run on main's
`database/scm_shipping_db.sql` reproduces the committed schema exactly and, run again, finds its own edits and changes
nothing; the migrations and entities scripts reproduce the service's files exactly. The realm script was not re-run (it
would add secrets to `.env`).

| Script | Writes | Run |
|---|---|---|
| `gen-shipping-schema-edits.py` | edits `database/scm_shipping_db.sql` in place: codes kept as references (facility, owner, customer, item, carrier, carrier service), the shipment's owner, service level, outbound / order / fulfillment numbers and one shipment per outbound order, order line numbers, packages weighed later (weight nullable), the simulator's booking columns (carrier, service, reason, detail, booked at) and label text, one OPEN manifest per facility and carrier (generated `open_manifest_key`), a package on one manifest, one ship confirmation per shipment, exception reason / comment / resolved at. **Run once, on the original schema**: it asserts on the text it changes | `python3 tools/codegen/gen-shipping-schema-edits.py` |
| `gen-shipping-migrations.py` | `db/migration` V1 (= `database/scm_shipping_db.sql`), V2 platform tenant, V3 append-only history and ship confirmations, and `db/seed-dev/R__dev_tenants.sql` | `python3 tools/codegen/gen-shipping-migrations.py` |
| `gen-shipping-entities.py` | the JPA entities and repositories of package `shipment`. Reuses the helpers of `gen-purchase-order-entities.py` | `python3 tools/codegen/gen-shipping-entities.py platform-services/shipping-service` |
| `gen-shipping-realm-additions.py` | `infrastructure/keycloak/realm/rollingstone-scm-shipping-additions.json` (service client with carrier-master's audience, web and 10 `scm-test-ship-*` clients) from the warehouse-outbound additions, and any missing secrets into `infrastructure/.env` (never printed) | `python3 tools/codegen/gen-shipping-realm-additions.py`, then `python3 infrastructure/keycloak/render-realm.py` |

Written by hand in warehouse-outbound-service for this one: `OutboundStaged` (in `engine/OutboundState`), the
`engine/ShipmentFeedback` listener on `scm.shipping.events.v1`, and the stand-in ship removed.

## mcp-gateway (7117, Python)

Run in this order. Checked on 2026-12-22 in a scratch copy of the repository:
- The schema-edits script, run on main's `database/scm_mcp_registry_db.sql`, reproduces the working schema exactly.
  Run again, it finds its own edits and changes nothing.
- The migrations script reproduces the module's `db/` folder exactly.
- The realm script was not re-run, because it would add secrets to `.env`.

| Script | Writes | Run |
|---|---|---|
| `gen-mcp-gateway-schema-edits.py` | Edits `database/scm_mcp_registry_db.sql` in place:<br>• grants per agent client (`agent_client_id`; the agent version is optional)<br>• the call ledger: agent, redacted arguments, correlation id, finish time and duration on `tool_request`; size and HTTP status on `tool_result`; detail on `tool_exception`<br>• proposals in `business_command`: type, agent, summary, rationale, payload, decision<br>Idempotent: a second run finds its own edits | `python3 tools/codegen/gen-mcp-gateway-schema-edits.py` |
| `gen-mcp-gateway-migrations.py` | Writes `src/mcp_gateway/db/migration`:<br>• V1 (= the schema)<br>• V2 PLATFORM tenant<br>• V3 append-only `authorization_check`, `tool_result` and `approval_binding`<br>It also writes `db/seed-dev/R__dev_tenants.sql`. The service's own runner applies them (`migrations.py`, table `schema_migration_history`) | `python3 tools/codegen/gen-mcp-gateway-migrations.py` |
| `gen-mcp-gateway-realm-additions.py` | Writes `infrastructure/keycloak/realm/rollingstone-scm-mcp-gateway-additions.json`:<br>• `scm-mcp-gateway` (token-exchange requester, audiences of the three domain services)<br>• `scm-mcp-gateway-web`<br>• 6 agent clients `scm-agent-*` (`ai-agent`, 5-minute tokens, tenant on the service account)<br>• 8 `scm-test-mcp-*` clients<br>• `acme.ai.governor` and `acme.ai.operator`<br>It also adds any missing secrets to `infrastructure/.env` (never printed) | `python3 tools/codegen/gen-mcp-gateway-realm-additions.py`, then `python3 infrastructure/keycloak/render-realm.py` |

## approval-inbox (7118, Python)

Run in this order. The schema-edits script is idempotent: a second run finds its own edits and changes nothing.

| Script | Writes | Run |
|---|---|---|
| `gen-approval-inbox-schema-edits.py` | Edits `database/scm_ai_hitl_db.sql` in place:<br>• `approval_policy`: command type, name, `min_magnitude`; stages name one or more roles<br>• `approval_request`: the proposal copied from mcp-gateway's ProposalCreated event (agent, tool call, summary, rationale, payload, size, current stage) and its outcome (decided, executed by, the domain service's answer)<br>• the roles a person held when deciding, exception detail, history actor, executed/failed metrics | `python3 tools/codegen/gen-approval-inbox-schema-edits.py` |
| `gen-approval-inbox-migrations.py` | Writes `src/approval_inbox/db/migration`:<br>• V1 (= the schema)<br>• V2 PLATFORM tenant<br>• V3 append-only `approval_candidate`, `approval_decision`, `approval_grant`, `grant_consumption`, `approval_history`<br>It also writes `db/seed-dev/R__dev_tenants.sql` | `python3 tools/codegen/gen-approval-inbox-migrations.py` |
| `gen-approval-inbox-realm-additions.py` | Writes `infrastructure/keycloak/realm/rollingstone-scm-approval-inbox-additions.json`:<br>• `scm-approval-inbox` (token-exchange requester, audiences of purchase-order-, inventory- and order-management-service)<br>• `scm-approval-inbox-web`<br>• 12 `scm-test-hitl-*` clients (tenant as a user attribute, a refresh token with client credentials so their tokens can be exchanged)<br>The approving people already exist (acme.buyer, acme.procurement, acme.controller, acme.orders, ...). It also adds any missing secrets to `infrastructure/.env` (never printed) | `python3 tools/codegen/gen-approval-inbox-realm-additions.py`, then `python3 infrastructure/keycloak/render-realm.py` |

## llm-gateway (7119, Python)

Run in this order. The schema-edits script is idempotent: a second run finds its own edits and changes nothing.

| Script | Writes | Run |
|---|---|---|
| `gen-llm-gateway-schema-edits.py` | Edits `database/scm_llm_gateway_db.sql` and `database/scm_ai_cost_db.sql` in place:<br>• routing policies per agent client, with the reason of each change<br>• `model_request`: agent client, requested / routed / served model, stream, `max_tokens`, estimated and actual cost, stop reason, error, latency<br>• `model_usage`: cache writes (5m and 1h), one row per attempt (`iteration_type`, model, cost)<br>• budgets per period (`DAY` / `MONTH`), reservations and usage events per request, override reasons<br>• fixes the broken `CHECK` of `cost_allocation` | `python3 tools/codegen/gen-llm-gateway-schema-edits.py` |
| `gen-llm-gateway-migrations.py` | Writes `src/llm_gateway/db/gateway/migration` and `db/cost/migration`:<br>• V1 (= the schema)<br>• V2 PLATFORM tenant<br>• V3 append-only evidence (routing decisions, usage, responses; reservation and usage events, charges, alerts)<br>It also writes `db/*/seed-dev/R__dev_tenants.sql` | `python3 tools/codegen/gen-llm-gateway-migrations.py` |
| `gen-llm-gateway-realm-additions.py` | Writes `infrastructure/keycloak/realm/rollingstone-scm-llm-gateway-additions.json`:<br>• `scm-llm-gateway` (the API audience)<br>• `scm-llm-gateway-web`<br>• 13 `scm-test-llm-*` clients (agents with `ai-agent`, governors, viewers, platform staff; audience and tenant in the token)<br>It also adds any missing secrets to `infrastructure/.env` (never printed) | `python3 tools/codegen/gen-llm-gateway-realm-additions.py`, then `python3 infrastructure/keycloak/render-realm.py` |

## Other tools

| Script | What | Run |
|---|---|---|
| `tools/check-staged-secrets.py` | before a commit: names any `infrastructure/.env` value (8+ characters) found in the staged diff, never the value itself | `python3 tools/check-staged-secrets.py` (from the repository root) |
| `tools/api-testing/newman-failures.py` | prints the failing requests of a newman JSON report, with the status and the start of the response body | `python3 tools/api-testing/newman-failures.py <report.json>` |
