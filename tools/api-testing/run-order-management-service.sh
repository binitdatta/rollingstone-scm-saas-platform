#!/usr/bin/env bash
# Runs the order-management-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (order-management additions imported), audit-service :7102, reference-data-service :7103,
#                  enterprise-service :7104, item-service :7105, warehouse-config-service :7107, customer-master-service :7108, inventory-service :7111 (with the
#                  trusted service path for allocate / release / issue), order-management-service :7114, warehouse-outbound-service :7115, `npm install` here.
#   Usage:         ./run-order-management-service.sh   (--env-var baseUrl=... / inventoryUrl=... for other ports)
#   Report:        reports/order-management-service.html
#   Re-runnable:   everything carries a per-run id. Each run releases 2 CS24 + 6 EA of COLA-330-CAN to the warehouse at DC-CHI, cancels
#                  them there at the end, gives every other reservation back, and leaves a sales channel CH<run>.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/order-management-service"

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
npx newman run "$COLLECTION_DIR/order-management-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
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
  --reporter-htmlextra-export "reports/order-management-service.html" \
  --reporter-htmlextra-title "order-management-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
