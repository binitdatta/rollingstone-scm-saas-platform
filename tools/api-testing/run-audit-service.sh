#!/usr/bin/env bash
# Runs the audit-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka up, MySQL + Keycloak up (audit additions imported), audit-service running on :7102,
#                  `npm install` done here.
#   Usage:         ./run-audit-service.sh            (add --env-var baseUrl=http://host:port to target another port)
#   Report:        reports/audit-service.html
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/audit-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/audit-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "securityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --env-var "auditorSecret=$(value SCM_TEST_AUDITOR_SECRET)" \
  --env-var "acmeAuditorSecret=$(value SCM_TEST_ACME_AUDITOR_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_AUDIT_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_AUDIT_PLATFORM_SUPPORT_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_AUDIT_ACME_TENANT_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_AUDIT_ACME_VIEWER_SECRET)" \
  --env-var "writerSecret=$(value SCM_TEST_AUDIT_WRITER_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/audit-service.html" \
  --reporter-htmlextra-title "audit-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
