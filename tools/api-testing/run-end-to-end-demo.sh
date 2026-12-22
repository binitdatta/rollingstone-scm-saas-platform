#!/usr/bin/env bash
# Runs the end-to-end demo collection (procure to ship) with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (every service's additions imported), and the services the flow passes through:
#                  platform 7101, audit 7102, enterprise 7104, item 7105, supplier 7106, warehouse-config 7107,
#                  customer 7108, carrier 7109, inventory 7111, purchase-order 7112, inbound 7113, order-management 7114,
#                  warehouse-outbound 7115, shipping 7116; `npm install` here. tools/run-demo.sh starts what is missing.
#   Usage:         ./run-end-to-end-demo.sh   (--env-var poUrl=... and so on for other ports)
#   Report:        reports/end-to-end-demo.html
#   Re-runnable:   everything carries a per-run id. Each run buys and receives 100 CS24 COLA-ZERO-330-CAN at DC-CHI,
#                  ships 30 EA of it, and closes DC-CHI's open SBX manifest (with whatever else is on it).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/end-to-end-demo"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

# Fail fast when a service the flow needs is not up (otherwise every request fails with ECONNREFUSED).
missing=""
for pair in platform:7101 audit:7102 enterprise:7104 item:7105 supplier:7106 warehouse:7107 customer:7108 carrier:7109 \
            inventory:7111 purchase-order:7112 inbound:7113 order-management:7114 warehouse-outbound:7115 shipping:7116; do
  if ! curl -fsS --max-time 5 "http://localhost:${pair##*:}/actuator/health" >/dev/null 2>&1; then
    missing="$missing ${pair%%:*}"
  fi
done
if [ -n "$missing" ]; then
  echo "Not answering:$missing - start them first: tools/scm-services.sh start$missing (or tools/run-demo.sh)" >&2
  exit 1
fi

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/end-to-end-demo.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "poBuyerSecret=$(value SCM_TEST_PO_ACME_BUYER_SECRET)" \
  --env-var "poBuyer2Secret=$(value SCM_TEST_PO_ACME_BUYER2_SECRET)" \
  --env-var "inbBuyerSecret=$(value SCM_TEST_INB_ACME_BUYER_SECRET)" \
  --env-var "inbAssociateSecret=$(value SCM_TEST_INB_ACME_ASSOCIATE_SECRET)" \
  --env-var "inbSupervisorSecret=$(value SCM_TEST_INB_ACME_SUPERVISOR_SECRET)" \
  --env-var "invAssociateSecret=$(value SCM_TEST_INVENTORY_ACME_ASSOCIATE_SECRET)" \
  --env-var "omOrdersSecret=$(value SCM_TEST_OM_ACME_ORDERS_SECRET)" \
  --env-var "woSupervisorSecret=$(value SCM_TEST_WO_ACME_SUPERVISOR_SECRET)" \
  --env-var "woAssociateSecret=$(value SCM_TEST_WO_ACME_ASSOCIATE_SECRET)" \
  --env-var "shipAssociateSecret=$(value SCM_TEST_SHIP_ACME_ASSOCIATE_SECRET)" \
  --env-var "shipSupervisorSecret=$(value SCM_TEST_SHIP_ACME_SUPERVISOR_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/end-to-end-demo.html" \
  --reporter-htmlextra-title "Rollingstone SCM - end-to-end demo (procure to ship)" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
