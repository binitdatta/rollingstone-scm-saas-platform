#!/usr/bin/env bash
# Runs the mcp-gateway Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (mcp-gateway additions imported), audit-service :7102, inventory-service :7111,
#                  purchase-order-service :7112, order-management-service :7114, mcp-gateway :7117, `npm install` here.
#   Usage:         ./run-mcp-gateway.sh   (--env-var baseUrl=http://localhost:17117 for the smoke port)
#   Report:        reports/mcp-gateway.html
#   Re-runnable:   each run makes three new proposals (one withdrawn, two left PENDING_APPROVAL until they expire), grants
#                  and revokes one tool, switches one tool off and on and changes one policy and restores it. Nothing changes
#                  in inventory, order-management or purchase-order: proposals are never executed by the gateway.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/mcp-gateway"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

BASE_URL="http://localhost:7117"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
for pair in "mcp-gateway|$BASE_URL|mcp-gateway" "inventory-service|http://localhost:7111|inventory" \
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
npx newman run "$COLLECTION_DIR/mcp-gateway.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "agentInvSecret=$(value SCM_AGENT_ACME_INVENTORY_CONTROLLER_SECRET)" \
  --env-var "agentBuyerSecret=$(value SCM_AGENT_ACME_BUYER_SECRET)" \
  --env-var "agentDeskSecret=$(value SCM_AGENT_ACME_ORDER_DESK_SECRET)" \
  --env-var "agentWaveSecret=$(value SCM_AGENT_ACME_WAVE_PLANNER_SECRET)" \
  --env-var "agentUngrantedSecret=$(value SCM_AGENT_ACME_UNGRANTED_SECRET)" \
  --env-var "agentNoRoleSecret=$(value SCM_AGENT_ACME_NO_ROLE_SECRET)" \
  --env-var "agentGlobexSecret=$(value SCM_AGENT_GLOBEX_BUYER_SECRET)" \
  --env-var "acmeGovernorSecret=$(value SCM_TEST_MCP_ACME_GOVERNOR_SECRET)" \
  --env-var "acmeOperatorSecret=$(value SCM_TEST_MCP_ACME_OPERATOR_SECRET)" \
  --env-var "acmeAdminSecret=$(value SCM_TEST_MCP_ACME_ADMIN_SECRET)" \
  --env-var "acmeViewerSecret=$(value SCM_TEST_MCP_ACME_VIEWER_SECRET)" \
  --env-var "acmeOrdersSecret=$(value SCM_TEST_MCP_ACME_ORDERS_SECRET)" \
  --env-var "globexGovernorSecret=$(value SCM_TEST_MCP_GLOBEX_GOVERNOR_SECRET)" \
  --env-var "platformSupportSecret=$(value SCM_TEST_MCP_PLATFORM_SUPPORT_SECRET)" \
  --env-var "platformAdminSecret=$(value SCM_TEST_MCP_PLATFORM_ADMIN_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/mcp-gateway.html" \
  --reporter-htmlextra-title "mcp-gateway - API and MCP tests" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
