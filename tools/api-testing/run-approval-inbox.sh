#!/usr/bin/env bash
# Runs the approval-inbox Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (mcp-gateway and approval-inbox additions imported), audit-service :7102,
#                  inventory-service :7111, purchase-order-service :7112, order-management-service :7114,
#                  mcp-gateway :7117 (with the approval sync), approval-inbox :7118, `npm install` here.
#   Usage:         ./run-approval-inbox.sh
#                  (--env-var baseUrl=http://localhost:17118 --env-var gwUrl=http://localhost:17117 for the smoke ports)
#   Report:        reports/approval-inbox.html
#   Re-runnable:   each run proposes 3 purchase orders, 3 order holds and 1 adjustment through the gateway and decides them.
#                  It cleans up what the approvals created: the 2 DRAFT purchase orders are cancelled, the FRAUD hold is
#                  released and the adjustment request is rejected in inventory (stock never changes). It changes the
#                  HOLD-STANDARD policy and restores it (two new policy versions per run).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/approval-inbox"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

BASE_URL="http://localhost:7118"
GW_URL="http://localhost:7117"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; gwUrl=*) GW_URL="${a#gwUrl=}";; esac
  fi
  prev="$a"
done
for pair in "approval-inbox|$BASE_URL|approval-inbox" "mcp-gateway|$GW_URL|mcp-gateway" "inventory-service|http://localhost:7111|inventory" \
            "purchase-order-service|http://localhost:7112|purchase-order" "order-management-service|http://localhost:7114|order-management" \
            "audit-service|http://localhost:7102|audit"; do
  IFS='|' read -r name url short <<< "$pair"
  if ! curl -fsS --max-time 5 "$url/actuator/health" >/dev/null 2>&1; then
    echo "$name is not answering on $url - start it first: tools/scm-services.sh start $short" >&2
    exit 1
  fi
done

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/approval-inbox.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "hitlAcmeBuyerSecret=$(value SCM_TEST_HITL_ACME_BUYER_SECRET)" \
  --env-var "hitlAcmeBuyer2Secret=$(value SCM_TEST_HITL_ACME_BUYER2_SECRET)" \
  --env-var "hitlAcmeProcurementSecret=$(value SCM_TEST_HITL_ACME_PROCUREMENT_SECRET)" \
  --env-var "hitlAcmeControllerSecret=$(value SCM_TEST_HITL_ACME_CONTROLLER_SECRET)" \
  --env-var "hitlAcmeManagerSecret=$(value SCM_TEST_HITL_ACME_MANAGER_SECRET)" \
  --env-var "hitlAcmeOrdersSecret=$(value SCM_TEST_HITL_ACME_ORDERS_SECRET)" \
  --env-var "hitlAcmeGovernorSecret=$(value SCM_TEST_HITL_ACME_GOVERNOR_SECRET)" \
  --env-var "hitlAcmeViewerSecret=$(value SCM_TEST_HITL_ACME_VIEWER_SECRET)" \
  --env-var "hitlAcmeAssociateSecret=$(value SCM_TEST_HITL_ACME_WAREHOUSE_ASSOCIATE_SECRET)" \
  --env-var "hitlGlobexBuyerSecret=$(value SCM_TEST_HITL_GLOBEX_BUYER_SECRET)" \
  --env-var "hitlPlatformSupportSecret=$(value SCM_TEST_HITL_PLATFORM_SUPPORT_SECRET)" \
  --env-var "hitlPlatformAdminSecret=$(value SCM_TEST_HITL_PLATFORM_ADMIN_SECRET)" \
  --env-var "agentBuyerSecret=$(value SCM_AGENT_ACME_BUYER_SECRET)" \
  --env-var "agentDeskSecret=$(value SCM_AGENT_ACME_ORDER_DESK_SECRET)" \
  --env-var "agentInvSecret=$(value SCM_AGENT_ACME_INVENTORY_CONTROLLER_SECRET)" \
  --env-var "gwViewerSecret=$(value SCM_TEST_MCP_ACME_VIEWER_SECRET)" \
  --env-var "gwOperatorSecret=$(value SCM_TEST_MCP_ACME_OPERATOR_SECRET)" \
  --env-var "poManagerSecret=$(value SCM_TEST_PO_ACME_MANAGER_SECRET)" \
  --env-var "omOrdersSecret=$(value SCM_TEST_OM_ACME_ORDERS_SECRET)" \
  --env-var "invManagerSecret=$(value SCM_TEST_INVENTORY_ACME_MANAGER_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/approval-inbox.html" \
  --reporter-htmlextra-title "approval-inbox - API tests, end to end" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
