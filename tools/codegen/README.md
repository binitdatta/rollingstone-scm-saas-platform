# Code generators used to build purchase-order-service

Kept as starting points for the next services (inbound, order-management, ...). Copy one, change the spec at its top,
run it once, then review and commit what it wrote. Python standard library only.

| Script | Writes | Run |
|---|---|---|
| `gen-purchase-order-entities.py` | the JPA entities and their repositories (one class per table, `GovernedEntity` base, column types that pass Hibernate `ddl-auto: validate`) | `python3 tools/codegen/gen-purchase-order-entities.py platform-services/purchase-order-service` |
| `gen-purchase-order-realm-additions.py` | `infrastructure/keycloak/realm/rollingstone-scm-purchase-order-additions.json` (service, web and `scm-test-po-*` clients, demo users) from the inventory additions, and appends any missing client secrets to `infrastructure/.env` (random, never printed) | `python3 tools/codegen/gen-purchase-order-realm-additions.py`, then `python3 infrastructure/keycloak/render-realm.py` |
| `gen-purchase-order-dev-seed.py` | `db/seed-dev/R__dev_tenants.sql` (order types from the template, demo orders; the issued one with a revision hashed over canonical JSON) | `python3 tools/codegen/gen-purchase-order-dev-seed.py <path to R__dev_tenants.sql>` |

The service code is the source of truth now: re-running a generator overwrites hand edits made since.
