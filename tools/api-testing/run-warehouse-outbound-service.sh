#!/usr/bin/env bash
# Runs the warehouse-outbound-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (warehouse-outbound additions imported), audit-service :7102, enterprise-service :7104,
#                  warehouse-config-service :7107, inventory-service :7111, order-management-service :7114 (it releases the orders
#                  and follows the warehouse's events), warehouse-outbound-service :7115, shipping-service :7116 (ships the
#                  staged order), carrier-master-service :7109 (shipping checks SBX/GROUND), `npm install` here.
#   Usage:         ./run-warehouse-outbound-service.sh   (--env-var baseUrl=... / omUrl=... / inventoryUrl=... for other ports)
#   Report:        reports/warehouse-outbound-service.html
#   Re-runnable:   everything carries a per-run id. Each run issues 28 EA of COLA-330-CAN at DC-CHI (order A: 24 + 4 picked,
#                  2 short and given back) and gives order B's 3 EA back.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/warehouse-outbound-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

# Fail fast when a service the run needs is not up (otherwise every request fails with ECONNREFUSED).
BASE_URL="http://localhost:7115"
OM_URL="http://localhost:7114"
SHIP_URL="http://localhost:7116"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; omUrl=*) OM_URL="${a#omUrl=}";; shippingUrl=*) SHIP_URL="${a#shippingUrl=}";; esac
  fi
  prev="$a"
done
for pair in "warehouse-outbound-service|$BASE_URL|warehouse-outbound" "order-management-service|$OM_URL|order-management" "shipping-service|$SHIP_URL|shipping"; do
  IFS='|' read -r name url short <<< "$pair"
  if ! curl -fsS --max-time 5 "$url/actuator/health" >/dev/null 2>&1; then
    echo "$name is not answering on $url - start it first: tools/scm-services.sh start $short" >&2
    exit 1
  fi
done

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/warehouse-outbound-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeAssociateSecret=$(value SCM_TEST_WO_ACME_ASSOCIATE_SECRET)" \
  --env-var "acmeAssociate2Secret=$(value SCM_TEST_WO_ACME_ASSOCIATE2_SECRET)" \
  --env-var "acmeSupervisorSecret=$(value SCM_TEST_WO_ACME_SUPERVISOR_SECRET)" \
  --env-var "acmeManagerSecret=$(value SCM_TEST_WO_ACME_MANAGER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_WO_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_WO_ACME_VIEWER_SECRET)" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_WO_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_WO_ACME_APPROVER_SECRET)" \
  --env-var "globexManagerSecret=$(value SCM_TEST_WO_GLOBEX_MANAGER_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_WO_INITECH_VIEWER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_WO_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformStewardSecret=$(value SCM_TEST_WO_PLATFORM_STEWARD_SECRET)" \
  --env-var "platformApproverSecret=$(value SCM_TEST_WO_PLATFORM_APPROVER_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_WO_PLATFORM_SUPPORT_SECRET)" \
  --env-var "omOrdersSecret=$(value SCM_TEST_OM_ACME_ORDERS_SECRET)" \
  --env-var "invAssociateSecret=$(value SCM_TEST_INVENTORY_ACME_ASSOCIATE_SECRET)" \
  --env-var "shipAssociateSecret=$(value SCM_TEST_SHIP_ACME_ASSOCIATE_SECRET)" \
  --env-var "shipSupervisorSecret=$(value SCM_TEST_SHIP_ACME_SUPERVISOR_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/warehouse-outbound-service.html" \
  --reporter-htmlextra-title "warehouse-outbound-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
