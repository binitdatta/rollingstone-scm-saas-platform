#!/usr/bin/env bash
# Runs the api-gateway Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (gateway additions imported), platform-management-service on :7101,
#                  audit-service on :7102, api-gateway on :7100, `npm install` done here.
#   Usage:         ./run-api-gateway.sh            (add --env-var baseUrl=http://host:port to target another port)
#   Report:        reports/api-gateway.html
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/api-gateway"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/api-gateway.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "gwPlatformAdminSecret=$(value SCM_TEST_GATEWAY_PLATFORM_ADMIN_SECRET)" \
  --env-var "gwIntegrationAdminSecret=$(value SCM_TEST_GATEWAY_INTEGRATION_ADMIN_SECRET)" \
  --env-var "gwSecurityAdminSecret=$(value SCM_TEST_GATEWAY_SECURITY_ADMIN_SECRET)" \
  --env-var "gwPlatformSupportSecret=$(value SCM_TEST_GATEWAY_PLATFORM_SUPPORT_SECRET)" \
  --env-var "gwAcmeTenantAdminSecret=$(value SCM_TEST_GATEWAY_ACME_TENANT_ADMIN_SECRET)" \
  --env-var "platformAppSecret=$(value SCM_GATEWAY_PLATFORM_APP_SECRET)" \
  --env-var "acmeAppSecret=$(value SCM_GATEWAY_ACME_APP_SECRET)" \
  --env-var "acmeBlockedSecret=$(value SCM_GATEWAY_ACME_BLOCKED_SECRET)" \
  --env-var "acmeUnregisteredSecret=$(value SCM_GATEWAY_ACME_UNREGISTERED_SECRET)" \
  --env-var "globexAppSecret=$(value SCM_GATEWAY_GLOBEX_APP_SECRET)" \
  --env-var "initechAppSecret=$(value SCM_GATEWAY_INITECH_APP_SECRET)" \
  --env-var "platformOnlySecret=$(value SCM_TEST_ACME_TENANT_ADMIN_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/api-gateway.html" \
  --reporter-htmlextra-title "api-gateway - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
