#!/usr/bin/env bash
# Runs the supplier-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (supplier additions imported), audit-service on :7102,
#                  reference-data-service on :7103 (countries, currencies, payment terms, incoterms, units),
#                  enterprise-service on :7104 (legal entities and facilities), item-service on :7105 (items and
#                  their packaging), supplier-service on :7106, `npm install` done here.
#   Usage:         ./run-supplier-service.sh     (add --env-var baseUrl=http://host:port to target another port)
#   Report:        reports/supplier-service.html
#   Re-runnable:   every code it creates carries a per-run id; each run leaves a SUSPENDED supplier SUP-<run> (with its
#                  site, contract K-<run>, sourced item S-<run>, lane, capacity and prices), an archived category
#                  C-<run> and a template supplier category TPL-<run> (copied to GLOBEX).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/supplier-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/supplier-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_SUPPLIER_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_SUPPLIER_ACME_APPROVER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_SUPPLIER_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_SUPPLIER_ACME_VIEWER_SECRET)" \
  --env-var "globexStewardSecret=$(value SCM_TEST_SUPPLIER_GLOBEX_STEWARD_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_SUPPLIER_INITECH_VIEWER_SECRET)" \
  --env-var "platformStewardSecret=$(value SCM_TEST_SUPPLIER_PLATFORM_STEWARD_SECRET)" \
  --env-var "platformApproverSecret=$(value SCM_TEST_SUPPLIER_PLATFORM_APPROVER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_SUPPLIER_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_SUPPLIER_PLATFORM_SUPPORT_SECRET)" \
  --env-var "serviceSecret=$(value SCM_SUPPLIER_SERVICE_CLIENT_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/supplier-service.html" \
  --reporter-htmlextra-title "supplier-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
