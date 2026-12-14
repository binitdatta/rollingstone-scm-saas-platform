#!/usr/bin/env bash
# Runs the enterprise-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (enterprise additions imported), audit-service on :7102,
#                  reference-data-service on :7103 (addresses and currencies are checked there),
#                  enterprise-service on :7104, `npm install` done here.
#   Usage:         ./run-enterprise-service.sh     (add --env-var baseUrl=http://host:port to target another port)
#   Report:        reports/enterprise-service.html
#   Re-runnable:   every code it creates carries a per-run id; each run leaves one INACTIVE facility F-<run>,
#                  its region R-<run>, a DRAFT enterprise E-<run> and a template capability CAP-<run>.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/enterprise-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/enterprise-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_ENT_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_ENT_ACME_APPROVER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_ENT_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_ENT_ACME_VIEWER_SECRET)" \
  --env-var "globexStewardSecret=$(value SCM_TEST_ENT_GLOBEX_STEWARD_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_ENT_INITECH_VIEWER_SECRET)" \
  --env-var "platformStewardSecret=$(value SCM_TEST_ENT_PLATFORM_STEWARD_SECRET)" \
  --env-var "platformApproverSecret=$(value SCM_TEST_ENT_PLATFORM_APPROVER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_ENT_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_ENT_PLATFORM_SUPPORT_SECRET)" \
  --env-var "serviceSecret=$(value SCM_ENTERPRISE_SERVICE_CLIENT_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/enterprise-service.html" \
  --reporter-htmlextra-title "enterprise-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
