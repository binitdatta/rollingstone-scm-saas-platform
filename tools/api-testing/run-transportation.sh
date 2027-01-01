#!/usr/bin/env bash
# Runs the transportation Postman collection (truck loads in shipping-service) with newman against the local stack.
# It first brings two orders of one can for Columbus to the dock at DC-CHI, weighed 450 kg each.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak; reference, enterprise, item, warehouse, customer, carrier, inventory, order-management,
#                  warehouse-outbound and shipping running; `npm install` here.
#   Usage:         ./run-transportation.sh
#   Report:        reports/transportation.html
#   Re-runnable:   each run ships two cans and leaves two closed loads and a cancelled one.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/transportation"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

if ! curl -fsS --max-time 5 "http://localhost:7116/actuator/health" >/dev/null 2>&1; then
  echo "shipping-service is not answering on http://localhost:7116 - start it first: tools/scm-services.sh start shipping" >&2
  exit 1
fi

mkdir -p "$HERE/reports"
cd "$HERE"
RUN="$(date +%m%d%H%M%S)"
python3 shipped_orders.py --dock "SO-TRN-${RUN}A" 450 > "reports/dock-a.txt" &
A=$!
python3 shipped_orders.py --dock "SO-TRN-${RUN}B" 450 > "reports/dock-b.txt" &
B=$!
wait $A; wait $B
read -r FIRST BOX1 < reports/dock-a.txt
read -r SECOND BOX2 < reports/dock-b.txt
rm -f reports/dock-a.txt reports/dock-b.txt
npx newman run "$COLLECTION_DIR/transportation.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "first=$FIRST" --env-var "second=$SECOND" --env-var "box1=$BOX1" --env-var "box2=$BOX2" \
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
  --reporter-htmlextra-export "reports/transportation.html" \
  --reporter-htmlextra-title "transportation - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
