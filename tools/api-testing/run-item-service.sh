#!/usr/bin/env bash
# Runs the item-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (item additions imported), audit-service on :7102,
#                  reference-data-service on :7103 (units, countries, document types are checked there),
#                  enterprise-service on :7104 (facilities and stock owners are checked there),
#                  item-service on :7105, `npm install` done here.
#   Usage:         ./run-item-service.sh     (add --env-var baseUrl=http://host:port to target another port)
#   Report:        reports/item-service.html
#   Re-runnable:   every code it creates carries a per-run id; each run leaves an INACTIVE item I-<run> (with its
#                  packaging, an in-store barcode 2xxxxxxxxxxx and details), its class C-<run> and product P-<run>,
#                  an assortment A-<run> and a template handling profile HP-<run> (copied to GLOBEX).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/item-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/item-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_ITEM_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_ITEM_ACME_APPROVER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_ITEM_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_ITEM_ACME_VIEWER_SECRET)" \
  --env-var "globexStewardSecret=$(value SCM_TEST_ITEM_GLOBEX_STEWARD_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_ITEM_INITECH_VIEWER_SECRET)" \
  --env-var "platformStewardSecret=$(value SCM_TEST_ITEM_PLATFORM_STEWARD_SECRET)" \
  --env-var "platformApproverSecret=$(value SCM_TEST_ITEM_PLATFORM_APPROVER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_ITEM_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_ITEM_PLATFORM_SUPPORT_SECRET)" \
  --env-var "serviceSecret=$(value SCM_ITEM_SERVICE_CLIENT_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/item-service.html" \
  --reporter-htmlextra-title "item-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
