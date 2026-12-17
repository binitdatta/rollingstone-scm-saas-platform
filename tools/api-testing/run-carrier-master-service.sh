#!/usr/bin/env bash
# Runs the carrier-master-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (carrier additions imported), audit-service on :7102,
#                  reference-data-service on :7103 (countries, currencies), enterprise-service on :7104 (facilities),
#                  carrier-master-service on :7109, `npm install` done here.
#   Usage:         ./run-carrier-master-service.sh     (add --env-var baseUrl=http://host:port to target another port)
#   Report:        reports/carrier-master-service.html
#   Re-runnable:   every code it creates carries a per-run id. Each run leaves in ACME an ACTIVE, qualified carrier PM<run>
#                  (contact, service LTL-X with limits, site CHI, two policies, operating authority, contract PM<run>-26
#                  with rate card RC-<run>, liftgate and fuel surcharge, 2 dry vans with capacity committed 30 days ahead,
#                  an API profile) on lane L-<run> between zones ZO-<run> and ZD-<run> (postal prefixes O<run>, D<run>,
#                  which match no real postal code); and a template equipment type TPL-<run> (copied to GLOBEX).
#                  The seeded carriers are only read, never changed.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/carrier-master-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

# Fail fast when the service is not up (otherwise every request fails with ECONNREFUSED).
BASE_URL="http://localhost:7109"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
if ! curl -fsS --max-time 5 "$BASE_URL/actuator/health" >/dev/null 2>&1; then
  echo "carrier-master-service is not answering on $BASE_URL - start it first: tools/scm-services.sh start carrier" >&2
  exit 1
fi

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/carrier-master-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_CARRIER_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_CARRIER_ACME_APPROVER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_CARRIER_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_CARRIER_ACME_VIEWER_SECRET)" \
  --env-var "globexStewardSecret=$(value SCM_TEST_CARRIER_GLOBEX_STEWARD_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_CARRIER_INITECH_VIEWER_SECRET)" \
  --env-var "platformStewardSecret=$(value SCM_TEST_CARRIER_PLATFORM_STEWARD_SECRET)" \
  --env-var "platformApproverSecret=$(value SCM_TEST_CARRIER_PLATFORM_APPROVER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_CARRIER_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_CARRIER_PLATFORM_SUPPORT_SECRET)" \
  --env-var "serviceSecret=$(value SCM_CARRIER_SERVICE_CLIENT_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/carrier-master-service.html" \
  --reporter-htmlextra-title "carrier-master-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
