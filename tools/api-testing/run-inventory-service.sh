#!/usr/bin/env bash
# Runs the inventory-service Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (inventory additions imported), audit-service on :7102,
#                  reference-data-service on :7103 (countries), enterprise-service on :7104 (facilities DC-CHI, DC-NJ and the
#                  legal entities), item-service on :7105 (base unit, lot / serial control, shelf life), warehouse-config-service
#                  on :7107 (locations and their rules), inventory-service on :7111, `npm install` done here.
#   Usage:         ./run-inventory-service.sh     (add --env-var baseUrl=http://host:port to target another port)
#   Report:        reports/inventory-service.html
#   Re-runnable:   every code it creates carries a per-run id. The run works in DC-NJ (WH-NJ-PICK-A-P-001 / -002), which
#                  the dev seed leaves empty, and ends by counting both shelves to zero - so DC-NJ is empty again and the
#                  next run starts clean. If a run stops half-way, the next run's FEFO checks may see its leftovers; its
#                  own clean-up count then empties DC-NJ again. It leaves behind: an ACTIVE stock status PM<run> (no stock),
#                  lots PMA-/PMB-<run>, an EMPTY pallet PM-<run>, a reversed receipt, a snapshot, a reconciliation, a closed
#                  recall and count, and a template status TPL<run> (copied to GLOBEX). The seeded DC-CHI stock is only read.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/inventory-service"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

# Fail fast when the service is not up (otherwise every request fails with ECONNREFUSED).
BASE_URL="http://localhost:7111"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
if ! curl -fsS --max-time 5 "$BASE_URL/actuator/health" >/dev/null 2>&1; then
  echo "inventory-service is not answering on $BASE_URL - start it first: tools/scm-services.sh start inventory" >&2
  exit 1
fi


mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/inventory-service.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "acmeAssociateSecret=$(value SCM_TEST_INVENTORY_ACME_ASSOCIATE_SECRET)" \
  --env-var "acmeSupervisorSecret=$(value SCM_TEST_INVENTORY_ACME_SUPERVISOR_SECRET)" \
  --env-var "acmeManagerSecret=$(value SCM_TEST_INVENTORY_ACME_MANAGER_SECRET)" \
  --env-var "acmeQualitySecret=$(value SCM_TEST_INVENTORY_ACME_QUALITY_SECRET)" \
  --env-var "acmeOrdersSecret=$(value SCM_TEST_INVENTORY_ACME_ORDERS_SECRET)" \
  --env-var "acmeControllerSecret=$(value SCM_TEST_INVENTORY_ACME_CONTROLLER_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_INVENTORY_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_INVENTORY_ACME_VIEWER_SECRET)" \
  --env-var "acmeStewardSecret=$(value SCM_TEST_INVENTORY_ACME_STEWARD_SECRET)" \
  --env-var "acmeApproverSecret=$(value SCM_TEST_INVENTORY_ACME_APPROVER_SECRET)" \
  --env-var "globexAssociateSecret=$(value SCM_TEST_INVENTORY_GLOBEX_ASSOCIATE_SECRET)" \
  --env-var "initechViewerSecret=$(value SCM_TEST_INVENTORY_INITECH_VIEWER_SECRET)" \
  --env-var "platformStewardSecret=$(value SCM_TEST_INVENTORY_PLATFORM_STEWARD_SECRET)" \
  --env-var "platformApproverSecret=$(value SCM_TEST_INVENTORY_PLATFORM_APPROVER_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_INVENTORY_PLATFORM_ADMIN_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_INVENTORY_PLATFORM_SUPPORT_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/inventory-service.html" \
  --reporter-htmlextra-title "inventory-service - API tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
