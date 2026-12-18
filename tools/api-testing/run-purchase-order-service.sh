#!/usr/bin/env bash
# Runs the purchase-order-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (purchase-order additions imported), audit-service on :7102,
#                  reference-data-service on :7103 (currencies, terms, incoterms), enterprise-service on :7104 (organizations,
#                  legal entities, facilities), item-service on :7105, supplier-service on :7106 (suppliers, sites, sourcing,
#                  contract prices, readiness), purchase-order-service on :7112, `npm install` done here.
#   Usage:         ./run-purchase-order-service.sh     (add --env-var baseUrl=http://host:port to target another port)
#   Report:        reports/purchase-order-service.html
#   Re-runnable:   every order and type it creates carries a per-run id (PM-<run>-A..E, type PM<run>). It leaves behind one
#                  CLOSED and four CANCELLED orders, and an ACTIVE template type PM<run> (copied to GLOBEX). The seeded
#                  orders PO-DEMO-0001 / -0002 are only read.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/purchase-order-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

# Fail fast when the service is not up (otherwise every request fails with ECONNREFUSED).
BASE_URL="http://localhost:7112"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
if ! curl -fsS --max-time 5 "$BASE_URL/actuator/health" >/dev/null 2>&1; then
  echo "purchase-order-service is not answering on $BASE_URL - start it first: tools/scm-services.sh start purchase-order" >&2
  exit 1
fi


mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/purchase-order-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeBuyerSecret=$(value SCM_TEST_PO_ACME_BUYER_SECRET)" \
  --env-var "acmeBuyer2Secret=$(value SCM_TEST_PO_ACME_BUYER2_SECRET)" \
  --env-var "acmeManagerSecret=$(value SCM_TEST_PO_ACME_MANAGER_SECRET)" \
  --env-var "acmeManager2Secret=$(value SCM_TEST_PO_ACME_MANAGER2_SECRET)" \
  --env-var "acmeFinanceSecret=$(value SCM_TEST_PO_ACME_FINANCE_SECRET)" \
  --env-var "acmeReceiverSecret=$(value SCM_TEST_PO_ACME_RECEIVER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_PO_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_PO_ACME_VIEWER_SECRET)" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_PO_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_PO_ACME_APPROVER_SECRET)" \
  --env-var "globexBuyerSecret=$(value SCM_TEST_PO_GLOBEX_BUYER_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_PO_INITECH_VIEWER_SECRET)" \
  --env-var "platformStewardSecret=$(value SCM_TEST_PO_PLATFORM_STEWARD_SECRET)" \
  --env-var "platformApproverSecret=$(value SCM_TEST_PO_PLATFORM_APPROVER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_PO_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_PO_PLATFORM_SUPPORT_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/purchase-order-service.html" \
  --reporter-htmlextra-title "purchase-order-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
