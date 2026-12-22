#!/usr/bin/env bash
# Runs the llm-gateway Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (llm-gateway additions imported), audit-service :7102,
#                  llm-gateway :7119 in SIMULATED mode (the default), `npm install` here.
#   Usage:         ./run-llm-gateway.sh
#                  (--env-var baseUrl=http://localhost:17119 for the smoke port)
#   Report:        reports/llm-gateway.html
#   Re-runnable:   restores agent 2's model and daily budget; its 50-cent override expires after an hour.
#                  Never point it at a gateway in LIVE mode: every call would go to the Claude API and cost money.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/llm-gateway"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

BASE_URL="http://localhost:7119"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
for pair in "llm-gateway|$BASE_URL|llm-gateway" "audit-service|http://localhost:7102|audit"; do
  IFS='|' read -r name url short <<< "$pair"
  if ! curl -fsS --max-time 5 "$url/actuator/health" >/dev/null 2>&1; then
    echo "$name is not answering on $url - start it first: tools/scm-services.sh start $short" >&2
    exit 1
  fi
done
if ! curl -fsS --max-time 5 "$BASE_URL/actuator/info" | grep -q '"providerMode":"SIMULATED"'; then
  echo "llm-gateway on $BASE_URL is not in SIMULATED mode: this run would call the Claude API and cost money. Stopping." >&2
  exit 1
fi

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/llm-gateway.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "llmAcmeAgent1Secret=$(value SCM_TEST_LLM_ACME_AGENT_1_SECRET)" \
  --env-var "llmAcmeAgent2Secret=$(value SCM_TEST_LLM_ACME_AGENT_2_SECRET)" \
  --env-var "llmAcmeNoRoleSecret=$(value SCM_TEST_LLM_ACME_NO_ROLE_SECRET)" \
  --env-var "llmGlobexAgentSecret=$(value SCM_TEST_LLM_GLOBEX_AGENT_SECRET)" \
  --env-var "llmPlatformAdminSecret=$(value SCM_TEST_LLM_PLATFORM_ADMIN_SECRET)" \
  --env-var "llmPlatformSupportSecret=$(value SCM_TEST_LLM_PLATFORM_SUPPORT_SECRET)" \
  --env-var "llmAcmeGovernorSecret=$(value SCM_TEST_LLM_ACME_GOVERNOR_SECRET)" \
  --env-var "llmAcmeOperatorSecret=$(value SCM_TEST_LLM_ACME_OPERATOR_SECRET)" \
  --env-var "llmAcmeAdminSecret=$(value SCM_TEST_LLM_ACME_ADMIN_SECRET)" \
  --env-var "llmAcmeFinanceSecret=$(value SCM_TEST_LLM_ACME_FINANCE_SECRET)" \
  --env-var "llmAcmeViewerSecret=$(value SCM_TEST_LLM_ACME_VIEWER_SECRET)" \
  --env-var "llmAcmeOrdersSecret=$(value SCM_TEST_LLM_ACME_ORDERS_SECRET)" \
  --env-var "llmGlobexGovernorSecret=$(value SCM_TEST_LLM_GLOBEX_GOVERNOR_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/llm-gateway.html" \
  --reporter-htmlextra-title "llm-gateway - API tests (simulated Claude)" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
