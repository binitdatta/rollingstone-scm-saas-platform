#!/usr/bin/env bash
# Runs Quinn's Postman collection with newman against the local stack, end to end.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (ai-workers and Quinn additions imported), and running: audit, inventory, order-management, warehouse-outbound,
#                  mcp-gateway, approval-inbox, llm-gateway in SIMULATED mode, agent-runtime, ai-audit, ai-workers. Quinn not paused.
#   Usage:         ./run-ai-workers-quinn.sh        Report: reports/ai-workers-quinn.html
#   Never run it while llm-gateway is LIVE, while Quinn has open cases, or while somebody else's urgent order waits at DC-CHI: all three are checked below.
#   Re-runnable:   six orders of one can at DC-CHI; they are cancelled at the end, also when the run fails.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
C="$ROOT/postman/ai-workers-quinn"
[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }
value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

for p in 7102 7111 7114 7115 7117 7118 7119 7120 7121 7122; do
  curl -fsS --max-time 5 "http://localhost:$p/actuator/health" >/dev/null 2>&1 || { echo "Nothing healthy on port $p - tools/scm-services.sh status" >&2; exit 1; }
done
curl -fsS --max-time 5 http://localhost:7119/actuator/info | grep -q '"providerMode":"SIMULATED"' || {
  echo "llm-gateway is not in SIMULATED mode: this test would cost money. Restart it with SCM_LLM_PROVIDER_MODE=SIMULATED" >&2; exit 1; }
# The secret goes in on stdin, not on the command line.
token=$(printf 'data-urlencode = "client_secret=%s"\n' "$(value SCM_TEST_AIWORKERS_ACME_SUPERVISOR_SECRET)" | curl -fsS --max-time 10 -K - -d grant_type=client_credentials \
  -d client_id=scm-test-aiworkers-acme-supervisor http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token | python3 -c 'import json,sys; print(json.load(sys.stdin)["access_token"])') || {
  echo "Keycloak does not know scm-test-aiworkers-acme-supervisor: import rollingstone-scm-ai-workers-quinn-additions.json first" >&2; exit 1; }
printf 'header = "Authorization: Bearer %s"\n' "$token" | curl -fsS --max-time 10 -K - 'http://localhost:7122/api/v1/workers/wave-planner/cases?status=ALL_OPEN' | python3 -c '
import json, sys
n = json.load(sys.stdin)["totalElements"]
sys.exit(f"Quinn has {n} open cases. This test would give them simulated advice, so it does not start." if n else 0)'
python3 "$HERE/wave_orders.py" check

PREFIX="SO-QNN-$(date +%m%d%H%M%S)"
clean() {
  code=$?
  python3 "$HERE/wave_orders.py" clean "$PREFIX" || code=1
  exit "$code"
}
trap clean EXIT

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$C/ai-workers-quinn.postman_collection.json" --environment "$C/local.postman_environment.json" \
  --env-var "orderPrefix=$PREFIX" \
  --env-var "aiwAcmeSupervisorSecret=$(value SCM_TEST_AIWORKERS_ACME_SUPERVISOR_SECRET)" \
  --env-var "aiwAcmeControllerSecret=$(value SCM_TEST_AIWORKERS_ACME_CONTROLLER_SECRET)" \
  --env-var "aiwAcmeGovernorSecret=$(value SCM_TEST_AIWORKERS_ACME_GOVERNOR_SECRET)" \
  --env-var "aiwAcmeAuditorSecret=$(value SCM_TEST_AIWORKERS_ACME_AUDITOR_SECRET)" \
  --env-var "aiwAcmeViewerSecret=$(value SCM_TEST_AIWORKERS_ACME_VIEWER_SECRET)" \
  --env-var "aiwGlobexAdminSecret=$(value SCM_TEST_AIWORKERS_GLOBEX_ADMIN_SECRET)" \
  --env-var "aiwServiceSecret=$(value SCM_AI_WORKERS_WAVE_ACME_SECRET)" \
  --env-var "agentWaveSecret=$(value SCM_AGENT_ACME_WAVE_PLANNER_SECRET)" \
  --env-var "hitlAcmeBuyerSecret=$(value SCM_TEST_HITL_ACME_BUYER_SECRET)" \
  --env-var "hitlAcmeManagerSecret=$(value SCM_TEST_HITL_ACME_MANAGER_SECRET)" \
  --env-var "omOrdersSecret=$(value SCM_TEST_OM_ACME_ORDERS_SECRET)" \
  --env-var "woSupervisorSecret=$(value SCM_TEST_WO_ACME_SUPERVISOR_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --env-var "aiauditAcmeAuditorSecret=$(value SCM_TEST_AIAUDIT_ACME_AUDITOR_SECRET)" \
  --reporters cli,htmlextra --reporter-htmlextra-export "reports/ai-workers-quinn.html" \
  --reporter-htmlextra-title "ai-workers: Quinn - API tests, end to end" --reporter-htmlextra-skipSensitiveData "$@"
