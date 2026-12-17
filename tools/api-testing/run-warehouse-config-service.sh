#!/usr/bin/env bash
# Runs the warehouse-config-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (warehouse additions imported), audit-service on :7102,
#                  reference-data-service on :7103 (business calendars), enterprise-service on :7104 (facilities),
#                  item-service on :7105 (temperature and handling profiles), warehouse-config-service on :7107,
#                  `npm install` done here.
#   Usage:         ./run-warehouse-config-service.sh     (add --env-var baseUrl=http://host:port to target another port)
#   Report:        reports/warehouse-config-service.html
#   Re-runnable:   every code it creates carries a per-run id. Each run leaves, in ACME's WH-NJ, an ACTIVE zone Z<run>
#                  (aisle AA, rack R1, locations L1-L3 with L2 BLOCKED, an archived L4, capacity, dock door, yard position,
#                  equipment, work areas W/P/X<run> with packing station PS1, pick path PP<run>, a strategy S<run> whose
#                  2-second window lies in the past, wave WV<run>, label LB<run> r1 INACTIVE + r2 ACTIVE), a location type
#                  LT-<run> with its FRAGILE rule, and a template zone type TPL-<run> (copied to GLOBEX). The first run on a
#                  fresh database also creates the DRAFT warehouse WH-IND for facility RC-IND; later runs get 409 there. The negative warehouse tests use DC-FRA and never create anything.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/warehouse-config-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

# Fail fast when the service is not up (otherwise every request fails with ECONNREFUSED).
BASE_URL="http://localhost:7107"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
if ! curl -fsS --max-time 5 "$BASE_URL/actuator/health" >/dev/null 2>&1; then
  echo "warehouse-config-service is not answering on $BASE_URL - start it first: tools/scm-services.sh start warehouse" >&2
  exit 1
fi

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/warehouse-config-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_WAREHOUSE_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_WAREHOUSE_ACME_APPROVER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_WAREHOUSE_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_WAREHOUSE_ACME_VIEWER_SECRET)" \
  --env-var "globexStewardSecret=$(value SCM_TEST_WAREHOUSE_GLOBEX_STEWARD_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_WAREHOUSE_INITECH_VIEWER_SECRET)" \
  --env-var "platformStewardSecret=$(value SCM_TEST_WAREHOUSE_PLATFORM_STEWARD_SECRET)" \
  --env-var "platformApproverSecret=$(value SCM_TEST_WAREHOUSE_PLATFORM_APPROVER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_WAREHOUSE_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_WAREHOUSE_PLATFORM_SUPPORT_SECRET)" \
  --env-var "serviceSecret=$(value SCM_WAREHOUSE_SERVICE_CLIENT_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/warehouse-config-service.html" \
  --reporter-htmlextra-title "warehouse-config-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
