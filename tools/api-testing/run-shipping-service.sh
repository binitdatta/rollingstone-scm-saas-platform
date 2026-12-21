#!/usr/bin/env bash
# Runs the shipping-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (shipping additions imported), audit-service :7102, enterprise-service :7104,
#                  warehouse-config-service :7107, carrier-master-service :7109 (carriers and services), inventory-service :7111,
#                  order-management-service :7114, warehouse-outbound-service :7115 (picks and stages the order),
#                  shipping-service :7116, `npm install` here.
#   Usage:         ./run-shipping-service.sh   (--env-var baseUrl=... / outboundUrl=... / omUrl=... for other ports)
#   Report:        reports/shipping-service.html
#   Re-runnable:   everything carries a per-run id. Each run issues 10 EA of COLA-330-CAN at DC-CHI and closes one SBX
#                  manifest of DC-CHI (with whatever else is on it).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/shipping-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

# Fail fast when a service the run needs is not up (otherwise every request fails with ECONNREFUSED).
BASE_URL="http://localhost:7116"
WO_URL="http://localhost:7115"
OM_URL="http://localhost:7114"
CARRIER_URL="http://localhost:7109"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; outboundUrl=*) WO_URL="${a#outboundUrl=}";; omUrl=*) OM_URL="${a#omUrl=}";; esac
  fi
  prev="$a"
done
for pair in "shipping-service|$BASE_URL|shipping" "warehouse-outbound-service|$WO_URL|warehouse-outbound" \
            "order-management-service|$OM_URL|order-management" "carrier-master-service|$CARRIER_URL|carrier"; do
  IFS='|' read -r name url short <<< "$pair"
  if ! curl -fsS --max-time 5 "$url/actuator/health" >/dev/null 2>&1; then
    echo "$name is not answering on $url - start it first: tools/scm-services.sh start $short" >&2
    exit 1
  fi
done

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/shipping-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeAssociateSecret=$(value SCM_TEST_SHIP_ACME_ASSOCIATE_SECRET)" \
  --env-var "acmeSupervisorSecret=$(value SCM_TEST_SHIP_ACME_SUPERVISOR_SECRET)" \
  --env-var "acmeManagerSecret=$(value SCM_TEST_SHIP_ACME_MANAGER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_SHIP_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_SHIP_ACME_VIEWER_SECRET)" \
  --env-var "acmeOrdersSecret=$(value SCM_TEST_SHIP_ACME_ORDERS_SECRET)" \
  --env-var "globexManagerSecret=$(value SCM_TEST_SHIP_GLOBEX_MANAGER_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_SHIP_INITECH_VIEWER_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_SHIP_PLATFORM_SUPPORT_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_SHIP_PLATFORM_ADMIN_SECRET)" \
  --env-var "omOrdersSecret=$(value SCM_TEST_OM_ACME_ORDERS_SECRET)" \
  --env-var "woSupervisorSecret=$(value SCM_TEST_WO_ACME_SUPERVISOR_SECRET)" \
  --env-var "woAssociateSecret=$(value SCM_TEST_WO_ACME_ASSOCIATE_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/shipping-service.html" \
  --reporter-htmlextra-title "shipping-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
