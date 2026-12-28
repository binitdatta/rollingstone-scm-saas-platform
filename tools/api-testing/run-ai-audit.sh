#!/usr/bin/env bash
# Runs the ai-audit Postman collection with newman against the local stack.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (agent-runtime and ai-audit additions imported), audit-service :7102,
#                  the services the scripted runs use (order-management :7114 for the order desk's tool), mcp-gateway :7117,
#                  llm-gateway :7119 (SCRIPTED or SIMULATED: no Claude cost), agent-runtime :7120, ai-audit :7121, `npm install` here.
#   Usage:         ./run-ai-audit.sh
#                  (--env-var baseUrl=http://localhost:17121 for the smoke port)
#   Report:        reports/ai-audit.html
#   Re-runnable:   each run gives two scripted tasks in agent-runtime (one lists backorders, one is refused by Claude), verifies
#                  the ACME and GLOBEX chains and anchors the ACME chain once. Evidence is only ever added: nothing to clean up.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/ai-audit"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

BASE_URL="http://localhost:7121"
prev=""
for a in "$@"; do
  if [ "$prev" = "--env-var" ]; then
    case "$a" in baseUrl=*) BASE_URL="${a#baseUrl=}";; esac
  fi
  prev="$a"
done
for pair in "ai-audit|$BASE_URL|ai-audit" "agent-runtime|http://localhost:7120|agent-runtime" "llm-gateway|http://localhost:7119|llm-gateway" \
            "mcp-gateway|http://localhost:7117|mcp-gateway" "order-management-service|http://localhost:7114|order-management" \
            "audit-service|http://localhost:7102|audit"; do
  IFS='|' read -r name url short <<< "$pair"
  if ! curl -fsS --max-time 5 "$url/actuator/health" >/dev/null 2>&1; then
    echo "$name is not answering on $url - start it first: tools/scm-services.sh start $short" >&2
    exit 1
  fi
done

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/ai-audit.postman_collection.json" \
  --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "aiauditAcmeAuditorSecret=$(value SCM_TEST_AIAUDIT_ACME_AUDITOR_SECRET)" \
  --env-var "aiauditAcmeGovernorSecret=$(value SCM_TEST_AIAUDIT_ACME_GOVERNOR_SECRET)" \
  --env-var "aiauditAcmeOperatorSecret=$(value SCM_TEST_AIAUDIT_ACME_OPERATOR_SECRET)" \
  --env-var "aiauditAcmeViewerSecret=$(value SCM_TEST_AIAUDIT_ACME_VIEWER_SECRET)" \
  --env-var "aiauditGlobexAuditorSecret=$(value SCM_TEST_AIAUDIT_GLOBEX_AUDITOR_SECRET)" \
  --env-var "aiauditPlatformAdminSecret=$(value SCM_TEST_AIAUDIT_PLATFORM_ADMIN_SECRET)" \
  --env-var "aiauditPlatformSupportSecret=$(value SCM_TEST_AIAUDIT_PLATFORM_SUPPORT_SECRET)" \
  --env-var "aiauditSecurityAdminSecret=$(value SCM_TEST_AIAUDIT_SECURITY_ADMIN_SECRET)" \
  --env-var "agentrtAcmeOperatorSecret=$(value SCM_TEST_AGENTRT_ACME_OPERATOR_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --reporters cli,htmlextra \
  --reporter-htmlextra-export "reports/ai-audit.html" \
  --reporter-htmlextra-title "ai-audit - API tests, end to end" \
  --reporter-htmlextra-skipSensitiveData \
  "$@"
