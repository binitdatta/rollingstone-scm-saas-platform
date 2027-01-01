#!/usr/bin/env bash
# Runs the returns Postman collection (customer returns in order-management-service) with newman against the local stack.
# It first ships an order from DC-CHI through order-management, warehouse-outbound and shipping, because only shipped goods come back.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak; reference, enterprise, item, warehouse, customer, carrier, inventory, order-management,
#                  warehouse-outbound and shipping running; `npm install` here.
#   Usage:         ./run-returns.sh
#   Report:        reports/returns.html
#   Re-runnable:   each run ships 64 CLOTH-MICROFIBER-3PK, returns 24 (1 is scrapped) and then brings the other 40 back as well.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/returns"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

# Fail fast when the service is not up (otherwise every request fails with ECONNREFUSED).
BASE_URL="http://localhost:7114"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
if ! curl -fsS --max-time 5 "$BASE_URL/actuator/health" >/dev/null 2>&1; then
  echo "order-management-service is not answering on $BASE_URL - start it first: tools/scm-services.sh start order-management" >&2
  exit 1
fi

mkdir -p "$HERE/reports"
cd "$HERE"
ORDER="SO-RTN-$(date +%m%d%H%M%S)"
python3 shipped_orders.py "$ORDER" CLOTH-MICROFIBER-3PK 4 12.5 CLOTH-MICROFIBER-3PK 60 12.5
CODE=0
npx newman run "$COLLECTION_DIR/returns.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "orderNumber=$ORDER" \
  --env-var "acmeAgentSecret=$(value SCM_TEST_OM_ACME_AGENT_SECRET)" \
  --env-var "acmeOrdersSecret=$(value SCM_TEST_OM_ACME_ORDERS_SECRET)" \
  --env-var "acmeOrders2Secret=$(value SCM_TEST_OM_ACME_ORDERS2_SECRET)" \
  --env-var "acmeFinanceSecret=$(value SCM_TEST_OM_ACME_FINANCE_SECRET)" \
  --env-var "acmeAssociateSecret=$(value SCM_TEST_OM_ACME_ASSOCIATE_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_OM_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_OM_ACME_VIEWER_SECRET)" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_OM_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_OM_ACME_APPROVER_SECRET)" \
  --env-var "globexOrdersSecret=$(value SCM_TEST_OM_GLOBEX_ORDERS_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_OM_INITECH_VIEWER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_OM_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformStewardSecret=$(value SCM_TEST_OM_PLATFORM_STEWARD_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_OM_PLATFORM_SUPPORT_SECRET)" \
  --env-var "woSupervisorSecret=$(value SCM_TEST_WO_ACME_SUPERVISOR_SECRET)" \
  --env-var "invAssociateSecret=$(value SCM_TEST_INVENTORY_ACME_ASSOCIATE_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/returns.html" \
  --reporter-htmlextra-title "returns - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@" || CODE=$?
python3 shipped_orders.py --bring-back "$ORDER"
exit $CODE
