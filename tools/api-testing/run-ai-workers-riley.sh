#!/usr/bin/env bash
# Runs Riley's Postman collection with newman against the local stack, end to end.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (ai-workers and Riley additions imported), and running: audit, supplier, inventory, purchase-order,
#                  mcp-gateway, approval-inbox, llm-gateway in SIMULATED mode, agent-runtime, ai-audit, ai-workers. Riley not paused.
#   Usage:         ./run-ai-workers-riley.sh        Report: reports/ai-workers-riley.html
#   Never run it while llm-gateway is LIVE, or while ACME has active reorder levels: their cases would get simulated advice (both checked below).
#   Re-runnable:   one item in DC-NJ; cancels its own orders and switches its own level off.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
C="$ROOT/postman/ai-workers-riley"
[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }
value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

for p in 7102 7106 7111 7112 7117 7118 7119 7120 7121 7122; do
  curl -fsS --max-time 5 "http://localhost:$p/actuator/health" >/dev/null 2>&1 || { echo "Nothing healthy on port $p - tools/scm-services.sh status" >&2; exit 1; }
done
curl -fsS --max-time 5 http://localhost:7119/actuator/info | grep -q '"providerMode":"SIMULATED"' || {
  echo "llm-gateway is not in SIMULATED mode: this test would cost money. Restart it with SCM_LLM_PROVIDER_MODE=SIMULATED" >&2; exit 1; }
# The secret goes in on stdin, not on the command line.
token=$(printf 'data-urlencode = "client_secret=%s"\n' "$(value SCM_TEST_AIWORKERS_ACME_BUYER_SECRET)" | curl -fsS --max-time 10 -K - -d grant_type=client_credentials \
  -d client_id=scm-test-aiworkers-acme-buyer http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token | python3 -c 'import json,sys; print(json.load(sys.stdin)["access_token"])') || {
  echo "Keycloak does not know scm-test-aiworkers-acme-buyer: import rollingstone-scm-ai-workers-riley-additions.json with Overwrite first" >&2; exit 1; }
printf 'header = "Authorization: Bearer %s"\n' "$token" | curl -fsS --max-time 10 -K - http://localhost:7122/api/v1/workers/buyer/levels | python3 -c '
import json, sys
on = [l["item"] + " in " + l["facility"] for l in json.load(sys.stdin)["levels"] if l["active"] and l["note"] != "API test"]
sys.exit("ACME has active reorder levels (" + ", ".join(on) + "). This test would give their cases simulated advice, so it does not start." if on else 0)'

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$C/ai-workers-riley.postman_collection.json" --environment "$C/local.postman_environment.json" \
  --env-var "aiwAcmeBuyerSecret=$(value SCM_TEST_AIWORKERS_ACME_BUYER_SECRET)" \
  --env-var "aiwAcmeControllerSecret=$(value SCM_TEST_AIWORKERS_ACME_CONTROLLER_SECRET)" \
  --env-var "aiwAcmeGovernorSecret=$(value SCM_TEST_AIWORKERS_ACME_GOVERNOR_SECRET)" \
  --env-var "aiwAcmeAuditorSecret=$(value SCM_TEST_AIWORKERS_ACME_AUDITOR_SECRET)" \
  --env-var "aiwAcmeViewerSecret=$(value SCM_TEST_AIWORKERS_ACME_VIEWER_SECRET)" \
  --env-var "aiwGlobexAdminSecret=$(value SCM_TEST_AIWORKERS_GLOBEX_ADMIN_SECRET)" \
  --env-var "aiwServiceSecret=$(value SCM_AI_WORKERS_PROCUREMENT_ACME_SECRET)" \
  --env-var "agentBuyerSecret=$(value SCM_AGENT_ACME_BUYER_SECRET)" \
  --env-var "hitlAcmeBuyerSecret=$(value SCM_TEST_HITL_ACME_BUYER_SECRET)" \
  --env-var "hitlAcmeProcurementSecret=$(value SCM_TEST_HITL_ACME_PROCUREMENT_SECRET)" \
  --env-var "poBuyerSecret=$(value SCM_TEST_PO_ACME_BUYER_SECRET)" \
  --env-var "poBuyer2Secret=$(value SCM_TEST_PO_ACME_BUYER2_SECRET)" \
  --env-var "poManagerSecret=$(value SCM_TEST_PO_ACME_MANAGER_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --env-var "aiauditAcmeAuditorSecret=$(value SCM_TEST_AIAUDIT_ACME_AUDITOR_SECRET)" \
  --reporters cli,htmlextra --reporter-htmlextra-export "reports/ai-workers-riley.html" \
  --reporter-htmlextra-title "ai-workers: Riley - API tests, end to end" --reporter-htmlextra-skipSensitiveData "$@"
