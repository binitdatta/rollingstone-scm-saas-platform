#!/usr/bin/env bash
# Runs the agent-runtime Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (agent-runtime additions imported with "Overwrite"), audit-service :7102,
#                  mcp-gateway :7117, approval-inbox :7118, llm-gateway :7119 in SIMULATED mode (the default),
#                  inventory-service :7111, purchase-order-service :7112, order-management-service :7114,
#                  agent-runtime :7120, `npm install` here.
#   Usage:         ./run-agent-runtime.sh
#                  (--env-var baseUrl=http://localhost:17120 for the smoke port)
#   Report:        reports/agent-runtime.html
#   Re-runnable:   each run uses its own request keys. Each run creates one DRAFT purchase order (10 cases of COLA-330-CAN).
#                  Never run it while llm-gateway is LIVE: the runs would call the Claude API and cost money (checked below).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/agent-runtime"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

BASE_URL="http://localhost:7120"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
for pair in "agent-runtime|$BASE_URL|agent-runtime" "llm-gateway|http://localhost:7119|llm-gateway" "mcp-gateway|http://localhost:7117|mcp-gateway" \
            "approval-inbox|http://localhost:7118|approval-inbox" "audit-service|http://localhost:7102|audit" \
            "inventory-service|http://localhost:7111|inventory" "purchase-order-service|http://localhost:7112|purchase-order" \
            "order-management-service|http://localhost:7114|order-management"; do
  IFS='|' read -r name url short <<< "$pair"
  if ! curl -fsS --max-time 5 "$url/actuator/health" >/dev/null 2>&1; then
    echo "$name is not answering on $url - start it first: tools/scm-services.sh start $short" >&2
    exit 1
  fi
done
if ! curl -fsS --max-time 5 "http://localhost:7119/actuator/info" | grep -q '"providerMode":"SIMULATED"'; then
  echo "llm-gateway is not in SIMULATED mode: the AI employees would call the Claude API and cost money. Stopping." >&2
  exit 1
fi

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/agent-runtime.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "agentrtAcmeOperatorSecret=$(value SCM_TEST_AGENTRT_ACME_OPERATOR_SECRET)" \
  --env-var "agentrtAcmeGovernorSecret=$(value SCM_TEST_AGENTRT_ACME_GOVERNOR_SECRET)" \
  --env-var "agentrtAcmeBuyerSecret=$(value SCM_TEST_AGENTRT_ACME_BUYER_SECRET)" \
  --env-var "agentrtAcmeOrdersSecret=$(value SCM_TEST_AGENTRT_ACME_ORDERS_SECRET)" \
  --env-var "agentrtAcmeViewerSecret=$(value SCM_TEST_AGENTRT_ACME_VIEWER_SECRET)" \
  --env-var "agentrtAcmeNoRoleSecret=$(value SCM_TEST_AGENTRT_ACME_NO_ROLE_SECRET)" \
  --env-var "agentrtAcmeAgentSecret=$(value SCM_TEST_AGENTRT_ACME_AGENT_SECRET)" \
  --env-var "agentrtGlobexOperatorSecret=$(value SCM_TEST_AGENTRT_GLOBEX_OPERATOR_SECRET)" \
  --env-var "agentrtPlatformAdminSecret=$(value SCM_TEST_AGENTRT_PLATFORM_ADMIN_SECRET)" \
  --env-var "agentrtPlatformSupportSecret=$(value SCM_TEST_AGENTRT_PLATFORM_SUPPORT_SECRET)" \
  --env-var "hitlAcmeBuyerSecret=$(value SCM_TEST_HITL_ACME_BUYER_SECRET)" \
  --env-var "poManagerSecret=$(value SCM_TEST_PO_ACME_MANAGER_SECRET)" \
  --env-var "llmAcmeViewerSecret=$(value SCM_TEST_LLM_ACME_VIEWER_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/agent-runtime.html" \
  --reporter-htmlextra-title "agent-runtime - API tests (simulated Claude, real gateways and inbox)" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
