# llm-gateway - runbook

Port 7119 (a second instance: 17119). Needs:
- MySQL on 3306 and Keycloak on 8080, standalone;
- Kafka on 9094 (Docker);
- Python 3.12 and uv;
- audit-service on 7102 for the audit checks of the API tests.

It does not need the other SCM services.

The Keycloak clients involved:
- `scm-llm-gateway`: the API audience.
- `scm-llm-gateway-web`: the UI sign-in, for ports 7119 and 17119.
- 13 `scm-test-llm-*` clients for the API tests: agents, governors, viewers, platform staff. Their tokens carry audience
  `scm-llm-gateway` and a tenant.

## 1. One-time: add the gateway's clients to Keycloak

```bash
python3 tools/codegen/gen-llm-gateway-realm-additions.py     # already run once; adds missing secrets to infrastructure/.env
python3 infrastructure/keycloak/render-realm.py              # writes infrastructure/keycloak/generated/ (git-ignored)
```

Then, in the Keycloak admin console:
1. Open realm `rollingstone-scm`, then Realm settings, then Action, then **Partial import**.
2. Choose `infrastructure/keycloak/generated/rollingstone-scm-llm-gateway-additions.json`.
3. Select clients and users, with **If a resource exists: Skip**.

The demo people already exist:
- `acme.ai.governor` (ai-governance-admin) changes models and budgets;
- `acme.viewer` reads;
- `platform.admin` and `platform.support` see every tenant.

The SCM agents `scm-agent-acme-*` (from mcp-gateway) do not have audience `scm-llm-gateway` yet. agent-runtime adds it
when it is built.

## 2. Start

```bash
tools/scm-services.sh start llm-gateway        # creates .venv with uv on first start; log in logs/llm-gateway.log
tools/scm-services.sh status
```

Or by hand, from the module folder:

```bash
cd platform-services/llm-gateway && uv sync && .venv/bin/llm-gateway
```

On start the gateway:
1. creates `scm_llm_gateway_db` and `scm_ai_cost_db` if they are missing;
2. runs both sets of migrations;
3. gives every ACTIVE tenant its catalog, routing default, price book and budgets;
4. starts the two outbox relays, the tenant sync (group `llm-gateway-tenant-sync`) and the reservation sweeper.

| Variable | Default |
|---|---|
| `SCM_LLM_GATEWAY_PORT` | 7119 |
| `SCM_LLM_GATEWAY_PUBLIC_URL` | `http://localhost:<port>` |
| `SCM_LLM_PROVIDER_MODE` | `SIMULATED` (no cost); `LIVE` calls the Claude API |
| `SCM_LLM_DEFAULT_MODEL` | `claude-opus-5-5` |
| `SCM_LLM_REFUSAL_FALLBACKS` | on (`fallbacks: "default"` on Opus 5.5 and Sonnet 5.5) |
| `SCM_LLM_BUDGET_AGENT_DAY` / `_AGENT_MONTH` / `_TENANT_DAY` / `_TENANT_MONTH` | 10 / 100 / 25 / 250 USD |
| `SCM_LLM_RESERVATION_TTL_MINUTES` | 20 |
| `SCM_LLM_PROVIDER_TIMEOUT_SECONDS` | 600 |
| `SCM_LLM_ANTHROPIC_BASE_URL` | unset (tests only: a stand-in of the Claude API) |
| `SCM_TENANT_SYNC_ENABLED`, `SCM_OUTBOX_RELAY_ENABLED` | on |
| `SCM_DEV_SEED` | on for the local profile |

### Live mode (costs money)

1. Install Anthropic's CLI (`brew install anthropics/tap/ant`).
2. Run `ant auth login` in your own terminal. It opens a browser sign-in to a Claude Console account, which is
   separate from claude.ai; API usage is billed to that Console organization.
3. If Claude Code warns that its own `/login` is expiring or has ended, run `/login` first. Otherwise Claude Code can
   switch to this sign-in without asking, and bill the conversation to that organization.
4. Start the gateway with `SCM_LLM_PROVIDER_MODE=LIVE`. The navbar then shows "Claude API (live)".

## 3. Use it (the demo path)

1. **An agent calls Claude.** By hand, with a test agent:

   ```bash
   set -a; . infrastructure/.env; set +a
   TOKEN=$(curl -s localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token -d grant_type=client_credentials \
     -d client_id=scm-test-llm-acme-agent-1 -d client_secret="$SCM_TEST_LLM_ACME_AGENT_1_SECRET" | jq -r .access_token)
   curl -s localhost:7119/v1/messages -H "Authorization: Bearer $TOKEN" -H 'content-type: application/json' \
     -d '{"model":"claude-opus-5-5","max_tokens":512,"messages":[{"role":"user","content":"simulate:text Stock looks fine"}]}' | jq
   ```

   Or with the SDK: `anthropic.Anthropic(base_url="http://localhost:7119", api_key=TOKEN)`.
2. **Look at the call.** Sign in at http://localhost:7119 as `acme.ai.governor` and open Model calls, then the call.
   It shows the routing decision, the four reservations (settled), the usage and the charges.
3. **Change the agent's model.** Open Agents, then `scm-test-llm-acme-agent-1`, choose Claude Sonnet 5.5, give a reason
   and submit. The next call answers from `claude-sonnet-5-5`. Choose "Back to the tenant default" to undo.
4. **Hit the hard stop.**
   1. On the same page, set the daily budget to 0.01 with a reason.
   2. Call again with `"max_tokens": 128000`: the answer is HTTP 402 `billing_error` with `BUDGET_EXHAUSTED`, and the
      overview shows a BLOCK alert.
   3. Grant an override (+0.50 for 1 hour): a small call passes again.
   4. Set the budget back to 10.
5. **Budgets** shows the tenant's and each agent's periods, overrides and alerts. **Models & prices** shows the price
   book.

## 4. Tests

```bash
cd platform-services/llm-gateway && uv run pytest -q
```

- Pricing tests: no database.
- The real SDK against a local stand-in of the Claude API: no network, no key.
- The whole gateway in-process with the SDK, on its own databases `scm_llm_gateway_pytest_db` and
  `scm_ai_cost_pytest_db`, which are dropped at the end.

API tests (newman), with real Keycloak tokens, against a gateway in SIMULATED mode:

```bash
python3 tools/api-testing/builders/build-llm-gateway-collection.py
cd tools/api-testing && ./run-llm-gateway.sh                       # report: reports/llm-gateway.html
./run-llm-gateway.sh --env-var baseUrl=http://localhost:17119      # the second instance
```

The runner refuses a gateway in LIVE mode. Each run restores agent 2's model and daily budget; its override expires
after an hour.

## 5. UI check

```bash
python3 tools/ui-testing/crawl-llm-gateway-ui.py                          # acme.ai.governor, every page
python3 tools/ui-testing/crawl-llm-gateway-ui.py --forms                  # model and budget forms, then puts them back
python3 tools/ui-testing/crawl-llm-gateway-ui.py --user acme.viewer       # no change forms
python3 tools/ui-testing/crawl-llm-gateway-ui.py --user platform.support --tenant GLOBEX
python3 tools/ui-testing/crawl-llm-gateway-ui.py --base http://localhost:17119
```

## 6. Troubleshooting

| Symptom | Cause |
|---|---|
| 401 `INVALID_TOKEN` at `/v1/messages` | the token lacks audience `scm-llm-gateway` (the client has no audience mapper), or it expired |
| 403 `NOT_AN_AGENT` | the client lacks the realm role `ai-agent` |
| 403 `TENANT_NOT_ACTIVE` | the tenant is not ACTIVE here: check Tenants and the tenant sync on the dashboard of platform staff |
| 402 `BUDGET_EXHAUSTED` | a budget's effective limit is used up or reserved; the message names the budget. Raise it or grant an override |
| 502 / 504 in LIVE mode | the Claude API could not be reached or did not answer in time; nothing was charged |
| `credit balance is too low` (LIVE) | the Console organization behind `ant auth login` has no credits |
| UI sign-in fails | the realm additions are not imported, or `scm-llm-gateway-web` lacks the port's redirect URI |
