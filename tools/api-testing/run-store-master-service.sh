#!/usr/bin/env bash
# Runs the store-master-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (store additions imported), audit-service on :7102,
#                  reference-data-service on :7103 (countries), enterprise-service on :7104 (facilities, organizations - and
#                  the STORE facilities of its dev seed), item-service on :7105 (items, case packs, assortments),
#                  store-master-service on :7110, `npm install` done here.
#   Usage:         ./run-store-master-service.sh     (add --env-var baseUrl=http://host:port to target another port)
#   Report:        reports/store-master-service.html
#   Re-runnable:   every code it creates carries a per-run id. Each run creates in enterprise-service an ACTIVE STORE
#                  facility STORE-PM-<run> (as the enterprise test steward and approver), and leaves in ACME an ACTIVE, OPEN
#                  store PM-<run> on it (hours, DC-CHI supply with a Monday truck, receiving limits, layout with shelf S1, the
#                  STORE-CORE-2026 assortment, milk stock levels and placement, pickup, BOPIS and curbside for postal prefix
#                  Q<run>, which matches no real postal code, a closed day 40 days ahead, cluster PMR-<run>, contact, POS
#                  code PM<run>); and a template store format TPL-<run> (copied to GLOBEX). The seeded stores are only read.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/store-master-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

# Fail fast when the service is not up (otherwise every request fails with ECONNREFUSED).
BASE_URL="http://localhost:7110"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
if ! curl -fsS --max-time 5 "$BASE_URL/actuator/health" >/dev/null 2>&1; then
  echo "store-master-service is not answering on $BASE_URL - start it first: tools/scm-services.sh start store" >&2
  exit 1
fi

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/store-master-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_STORE_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_STORE_ACME_APPROVER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_STORE_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_STORE_ACME_VIEWER_SECRET)" \
  --env-var "globexStewardSecret=$(value SCM_TEST_STORE_GLOBEX_STEWARD_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_STORE_INITECH_VIEWER_SECRET)" \
  --env-var "platformStewardSecret=$(value SCM_TEST_STORE_PLATFORM_STEWARD_SECRET)" \
  --env-var "platformApproverSecret=$(value SCM_TEST_STORE_PLATFORM_APPROVER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_STORE_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_STORE_PLATFORM_SUPPORT_SECRET)" \
  --env-var "serviceSecret=$(value SCM_STORE_SERVICE_CLIENT_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --env-var "entStewardSecret=$(value SCM_TEST_ENT_ACME_STEWARD_SECRET)" \
  --env-var "entApproverSecret=$(value SCM_TEST_ENT_ACME_APPROVER_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/store-master-service.html" \
  --reporter-htmlextra-title "store-master-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
