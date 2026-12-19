#!/usr/bin/env bash
# Runs the inbound-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (inbound additions imported), audit-service :7102, enterprise-service :7104,
#                  item-service :7105, supplier-service :7106, warehouse-config-service :7107, inventory-service :7111 and
#                  purchase-order-service :7112 (both with the trusted service path), inbound-service :7113, `npm install` here.
#   Usage:         ./run-inbound-service.sh   (--env-var baseUrl=... / poUrl=... / inventoryUrl=... for other ports)
#   Report:        reports/inbound-service.html
#   Re-runnable:   everything carries a per-run id. Each run buys three purchase orders (PI-<run>-A..C, 750 CS24 cola in all),
#                  receives 710 cases into DC-CHI stock (owner ACME-US) and leaves a template type IB<run>.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/inbound-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

# Fail fast when the service is not up (otherwise every request fails with ECONNREFUSED).
BASE_URL="http://localhost:7113"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
if ! curl -fsS --max-time 5 "$BASE_URL/actuator/health" >/dev/null 2>&1; then
  echo "inbound-service is not answering on $BASE_URL - start it first: tools/scm-services.sh start inbound" >&2
  exit 1
fi


mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/inbound-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeAssociateSecret=$(value SCM_TEST_INB_ACME_ASSOCIATE_SECRET)" \
  --env-var "acmeAssociate2Secret=$(value SCM_TEST_INB_ACME_ASSOCIATE2_SECRET)" \
  --env-var "acmeSupervisorSecret=$(value SCM_TEST_INB_ACME_SUPERVISOR_SECRET)" \
  --env-var "acmeManagerSecret=$(value SCM_TEST_INB_ACME_MANAGER_SECRET)" \
  --env-var "acmeControllerSecret=$(value SCM_TEST_INB_ACME_CONTROLLER_SECRET)" \
  --env-var "acmeBuyerSecret=$(value SCM_TEST_INB_ACME_BUYER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_INB_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_INB_ACME_VIEWER_SECRET)" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_INB_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_INB_ACME_APPROVER_SECRET)" \
  --env-var "globexAssociateSecret=$(value SCM_TEST_INB_GLOBEX_ASSOCIATE_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_INB_INITECH_VIEWER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_INB_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_INB_PLATFORM_SUPPORT_SECRET)" \
  --env-var "poBuyerSecret=$(value SCM_TEST_PO_ACME_BUYER_SECRET)" \
  --env-var "poBuyer2Secret=$(value SCM_TEST_PO_ACME_BUYER2_SECRET)" \
  --env-var "invAssociateSecret=$(value SCM_TEST_INVENTORY_ACME_ASSOCIATE_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/inbound-service.html" \
  --reporter-htmlextra-title "inbound-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
