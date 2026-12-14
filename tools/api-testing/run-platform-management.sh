#!/usr/bin/env bash
# Runs the platform-management-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: docker compose stack up (infrastructure/), service running on :7101, `npm install` done here.
#   Usage:         ./run-platform-management.sh
#   Report:        reports/platform-management-service.html
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/platform-management-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/platform-management-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "platformAdminSecret=$(value SCM_TEST_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_PLATFORM_SUPPORT_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_ACME_TENANT_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_ACME_TENANT_VIEWER_SECRET)" \
  --env-var "globexAdminSecret=$(value SCM_TEST_GLOBEX_TENANT_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/platform-management-service.html" \
  --reporter-htmlextra-title "platform-management-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
