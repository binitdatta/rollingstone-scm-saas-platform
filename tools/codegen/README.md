# Code generators used to build purchase-order-service and inbound-service

Kept as starting points for the next services (order-management, warehouse-outbound, ...). Copy one, change the spec at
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

## Other tools

| Script | What | Run |
|---|---|---|
| `tools/check-staged-secrets.py` | before a commit: names any `infrastructure/.env` value (8+ characters) found in the staged diff, never the value itself | `python3 tools/check-staged-secrets.py` (from the repository root) |
| `tools/api-testing/newman-failures.py` | prints the failing requests of a newman JSON report, with the status and the start of the response body | `python3 tools/api-testing/newman-failures.py <report.json>` |
