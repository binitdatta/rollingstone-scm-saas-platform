#!/usr/bin/env bash
# Runs the customer-master-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (customer additions imported), audit-service on :7102,
#                  reference-data-service on :7103 (currencies, payment terms, tax classes, reason codes),
#                  enterprise-service on :7104 (selling legal entities), item-service on :7105 (items and packaging),
#                  customer-master-service on :7108, `npm install` done here.
#   Usage:         ./run-customer-master-service.sh     (add --env-var baseUrl=http://host:port to target another port)
#   Report:        reports/customer-master-service.html
#   Re-runnable:   every code it creates carries a per-run id. Each run leaves in ACME an ACTIVE customer C-<run> with
#                  addresses HQ and DC, contact ORDERS, account PM-<run> (credit APPROVED 100000, ship-to DC, bill-to HQ,
#                  KEY_ACCOUNT service, a Monday window, XPO, an exemption certificate and tax profile, item code X-<run>,
#                  return policy, EDI identity ZZ:<run>, buying group C-MIDWEST-GROCERS, a released FRAUD hold); a person
#                  P-<run> whose personal data was erased by request ER-<run>; and a template customer group TPL-<run>
#                  (copied to GLOBEX). The seeded customers are only read, never changed.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/customer-master-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

# Fail fast when the service is not up (otherwise every request fails with ECONNREFUSED).
BASE_URL="http://localhost:7108"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
if ! curl -fsS --max-time 5 "$BASE_URL/actuator/health" >/dev/null 2>&1; then
  echo "customer-master-service is not answering on $BASE_URL - start it first: tools/scm-services.sh start customer" >&2
  exit 1
fi

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/customer-master-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_CUSTOMER_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_CUSTOMER_ACME_APPROVER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_CUSTOMER_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_CUSTOMER_ACME_VIEWER_SECRET)" \
  --env-var "globexStewardSecret=$(value SCM_TEST_CUSTOMER_GLOBEX_STEWARD_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_CUSTOMER_INITECH_VIEWER_SECRET)" \
  --env-var "platformStewardSecret=$(value SCM_TEST_CUSTOMER_PLATFORM_STEWARD_SECRET)" \
  --env-var "platformApproverSecret=$(value SCM_TEST_CUSTOMER_PLATFORM_APPROVER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_CUSTOMER_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_CUSTOMER_PLATFORM_SUPPORT_SECRET)" \
  --env-var "serviceSecret=$(value SCM_CUSTOMER_SERVICE_CLIENT_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/customer-master-service.html" \
  --reporter-htmlextra-title "customer-master-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
