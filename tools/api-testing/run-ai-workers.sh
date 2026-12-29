#!/usr/bin/env bash
# Runs the ai-workers Postman collection with newman against the local stack, end to end.
# Secrets are read from infrastructure/.env and passed as --env-var: they never enter a file under version control.
#
#   Prerequisites: Kafka, MySQL, Keycloak (ai-workers additions imported), and running: audit, inventory, mcp-gateway,
#                  approval-inbox, llm-gateway in SIMULATED mode, agent-runtime, ai-audit, ai-workers. Kai not paused.
#   Usage:         ./run-ai-workers.sh        Report: reports/ai-workers.html
#   Never run it while llm-gateway is LIVE: Kai's runs would cost money (checked below).
#   Re-runnable:   works in the test facility DC-NJ, decides only about its own records, and leaves it empty.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
ENV_FILE="$ROOT/infrastructure/.env"
COLLECTION_DIR="$ROOT/postman/ai-workers"

[ -f "$ENV_FILE" ] || { echo "Missing $ENV_FILE (copy .env.example and fill it)" >&2; exit 1; }

value() { grep -E "^$1=" "$ENV_FILE" | head -1 | cut -d= -f2-; }

for p in 7102 7111 7117 7118 7119 7120 7121 7122; do
  curl -fsS --max-time 5 "http://localhost:$p/actuator/health" >/dev/null 2>&1 || { echo "Nothing healthy on port $p - tools/scm-services.sh status" >&2; exit 1; }
done
curl -fsS --max-time 5 http://localhost:7119/actuator/info | grep -q '"providerMode":"SIMULATED"' || {
  echo "llm-gateway is not in SIMULATED mode: this test would cost money. Restart it with SCM_LLM_PROVIDER_MODE=SIMULATED" >&2; exit 1; }

# The Keycloak import must be there, or every later step would only wait in vain. The secret goes in on stdin, not on the command line.
printf 'data-urlencode = "client_secret=%s"\n' "$(value SCM_AI_WORKERS_ACME_SECRET)" | curl -fsS --max-time 10 -o /dev/null -K - \
  -d grant_type=client_credentials -d client_id=scm-ai-workers-acme http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token || {
  echo "Keycloak does not know scm-ai-workers-acme: import rollingstone-scm-ai-workers-additions.json into the realm rollingstone-scm first" >&2; exit 1; }

mkdir -p "$HERE/reports"
cd "$HERE"
npx newman run "$COLLECTION_DIR/ai-workers.postman_collection.json" --environment "$COLLECTION_DIR/local.postman_environment.json" \
  --env-var "aiwAcmeControllerSecret=$(value SCM_TEST_AIWORKERS_ACME_CONTROLLER_SECRET)" \
  --env-var "aiwAcmeGovernorSecret=$(value SCM_TEST_AIWORKERS_ACME_GOVERNOR_SECRET)" \
  --env-var "aiwAcmeAuditorSecret=$(value SCM_TEST_AIWORKERS_ACME_AUDITOR_SECRET)" \
  --env-var "aiwAcmeViewerSecret=$(value SCM_TEST_AIWORKERS_ACME_VIEWER_SECRET)" \
  --env-var "aiwGlobexAdminSecret=$(value SCM_TEST_AIWORKERS_GLOBEX_ADMIN_SECRET)" \
  --env-var "aiwPlatformSupportSecret=$(value SCM_TEST_AIWORKERS_PLATFORM_SUPPORT_SECRET)" \
  --env-var "aiwServiceAcmeSecret=$(value SCM_AI_WORKERS_ACME_SECRET)" \
  --env-var "acmeAssociateSecret=$(value SCM_TEST_INVENTORY_ACME_ASSOCIATE_SECRET)" \
  --env-var "acmeSupervisorSecret=$(value SCM_TEST_INVENTORY_ACME_SUPERVISOR_SECRET)" \
  --env-var "acmeControllerSecret=$(value SCM_TEST_INVENTORY_ACME_CONTROLLER_SECRET)" \
  --env-var "acmeManagerSecret=$(value SCM_TEST_INVENTORY_ACME_MANAGER_SECRET)" \
  --env-var "hitlAcmeControllerSecret=$(value SCM_TEST_HITL_ACME_CONTROLLER_SECRET)" \
  --env-var "auditSecurityAdminSecret=$(value SCM_TEST_SECURITY_ADMIN_SECRET)" \
  --env-var "aiauditAcmeAuditorSecret=$(value SCM_TEST_AIAUDIT_ACME_AUDITOR_SECRET)" \
  --reporters cli,htmlextra --reporter-htmlextra-export "reports/ai-workers.html" \
  --reporter-htmlextra-title "ai-workers - API tests, end to end" --reporter-htmlextra-skipSensitiveData "$@"
