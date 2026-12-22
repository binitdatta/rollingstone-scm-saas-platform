# llm-gateway

Phase 2, port **7119**, Python 3.12 + Flask/Starlette. The one door through which the SCM's AI agents call Claude.

An agent uses the official Anthropic SDK as it would against the Claude API, with two changes: `base_url` is the gateway
and the credential is the agent's Keycloak access token.

```python
import anthropic
client = anthropic.Anthropic(base_url="http://localhost:7119", api_key=keycloak_access_token)
msg = client.messages.create(model="claude-opus-5-5", max_tokens=2048, messages=[{"role": "user", "content": "..."}])
```

On each call the gateway does five things:
- **decides the model**: Claude Opus 5.5 for every agent unless an AI governance admin gave the agent Sonnet 5.5 or
  Haiku 5.5;
- **adds the gateway's parameters**: server-side refusal fallbacks (`fallbacks: "default"`) on Opus 5.5 and Sonnet 5.5;
- **stops the call before it costs anything** if its worst case would break a budget (agent and tenant, day and month,
  in USD);
- **meters what the API reports** (per attempt, cache reads and writes included), prices it with the tenant's price book
  and charges it;
- **records** the call, its routing decision, its usage and its cost.

It never stores prompts or replies, only their SHA-256.

Two databases:
- `scm_llm_gateway_db`: catalog, routing, requests, attempts, usage, errors and metrics.
- `scm_ai_cost_db`: price book, budgets and periods, reservations, usage events, rated charges and alerts.

## What it does

### One call (`proxy.py`)

1. **Identity.** The token is the agent's Keycloak access token, sent as `Authorization: Bearer` (SDK 2.x sends an API
   key that way) or `X-Api-Key`.
   - The token needs audience `scm-llm-gateway`, the realm role `ai-agent` and a `tenant_id`.
   - The agent is the token's client id (`azp`).
   - Optional headers: `X-Agent-Run-Id` (UUID) and `X-Agent-Version`.
2. **Record and route** (`catalog.resolve`). The agent's routing policy `AGENT:<client>` applies, or else
   `TENANT-DEFAULT`.
   - The request's `model` is replaced by the routed model.
   - A deployment whose circuit is OPEN is skipped. A circuit opens after 5 provider failures in a row and is probed
     again after 30 s.
   - The decision and its reason are recorded, including the model the request named.
3. **Gateway parameters.** For Opus 5.5 and Sonnet 5.5 the gateway adds `fallbacks: "default"` and the beta
   `server-side-fallback-2026-07-01`, unless the request already sets `fallbacks`. Turn this off with
   `SCM_LLM_REFUSAL_FALLBACKS=false`.
4. **Reserve** (`budgets.reserve`). The worst case is reserved on four budget periods: agent today, agent this month,
   tenant today and tenant this month.
   - Worst case = the whole prompt at the dearest input rate it can be billed at, plus `max_tokens` of output, on the
     dearest model that may answer.
   - "Dearest input rate" means a cache write when the request marks cache breakpoints.
   - "Dearest model" includes the refusal-fallback models at $5 / $25 per MTok.
   - If any period would go over its effective limit (limit + active overrides), the call is refused:
     - HTTP 402 `billing_error`, with `errorCode: BUDGET_EXHAUSTED` and `x-should-retry: false`;
     - a BLOCK alert is raised;
     - nothing reaches the provider.
5. **Call** the provider: the Claude API through the SDK (`LIVE`) or the simulated Claude (`SIMULATED`, the default).
   - The gateway's own client never retries (`max_retries=0`); the agent's SDK retries what is retryable.
   - Errors pass through unchanged: status, body, `retry-after`, `x-should-retry` and `request-id`.
   - A stream is relayed as it arrives and metered on the way.
6. **Settle** (`budgets.settle`). The reported usage becomes one item per attempt (`usage.iterations` when a fallback
   ran, else the top-level usage). Each item is priced at its own model's rates, and Haiku above 100K prompt tokens uses
   its long-context rates.
   - Rows written: `usage_event`, `usage_component`, `rated_charge`, `charge_commitment` and `budget_charge`. The real
     cost replaces the reservation.
   - Crossing 80 % or 100 % of a period raises an alert.
   - A failed call releases its reservation. A reservation that is never settled (the process died) expires after
     20 minutes (`Sweeper`).

Every response carries `x-scm-request-id`, `x-scm-routed-model`, `x-scm-provider`, `x-scm-reserved-usd` and
`x-correlation-id`.

Statuses of a call:
- `RECEIVED`, then `IN_PROGRESS`;
- then one of `COMPLETED`, `REFUSAL` (the model declined, `stop_reason: refusal`), `REFUSED_BUDGET`, `PROVIDER_ERROR`
  or `CLIENT_CANCELLED` (the agent hung up mid-stream; what was metered so far is charged and marked partial).

### Simulated Claude (`providers.SimulatedProvider`)

The default mode: no network, no key, no cost. Usage is about 1 token per 4 characters and is priced as if real, so
budgets can be tested. Lines in the last user message steer it:

| Line | Reply |
|---|---|
| `simulate:text Hello` | exactly that text |
| `simulate:tool check_stock {"sku": "X"}` | a `tool_use` block |
| `simulate:tokens 5000` | 5000 output tokens reported |
| `simulate:refusal` | `stop_reason: refusal` |
| `simulate:fallback` | Opus 5.5 declines, Claude Opus 4.8 answers (`usage.iterations`) |
| `simulate:error 529` | the API's error for that status (429, 529, 500, 400) |

`cache_control` anywhere in the request makes 80 % of the prompt a cache write, or a cache read if the same prefix was
seen in the last 5 minutes.

### Live Claude

Set `SCM_LLM_PROVIDER_MODE=LIVE`. The SDK finds its credential as usual. On a developer Mac that is
`ant auth login`, a browser sign-in to a Claude Console account (separate from claude.ai); `ANTHROPIC_API_KEY` works
too. Usage is billed to that Console organization. Run the newman collection only against `SIMULATED`: its runner
refuses a LIVE gateway.

### Prices (`models.py`, price book `CLAUDE-API-LIST-USD` v1)

USD per million tokens:

| Model | Input | Output | Cache read | Cache write 5m / 1h |
|---|---|---|---|---|
| claude-opus-5-5 (default) | 4 | 20 | 0.20 | 5 / 8 |
| claude-sonnet-5-5 | 2 | 10 | 0.10 | 2.50 / 4 |
| claude-haiku-5-5 (≤ 100K prompt) | 0.10 | 0.50 | 0.01 | 0.125 / 0.20 |
| claude-haiku-5-5 (> 100K prompt) | 0.50 | 2.50 | 0.05 | 0.625 / 1.00 |
| claude-opus-5, claude-opus-4-8 (fallback only) | 5 | 25 | 0.50 | 6.25 / 10 |
| claude-sonnet-5 (fallback only) | 2 | 10 | 0.20 | 2.50 / 4 |

### Budgets

Each tenant gets daily and monthly tenant budgets. Each agent gets its own on its first call. Defaults (environment):

| Budget | Day | Month |
|---|---|---|
| agent | `SCM_LLM_BUDGET_AGENT_DAY` = 10 | `SCM_LLM_BUDGET_AGENT_MONTH` = 100 |
| tenant | `SCM_LLM_BUDGET_TENANT_DAY` = 25 | `SCM_LLM_BUDGET_TENANT_MONTH` = 250 |

- Periods are UTC days and months.
- A change is a new policy version with its reason; the running period follows the newest version.
- An override adds money to the running period only, until it expires (1–744 hours).

### Events and audit (`outbox.py`)

Events go to `scm.llm-gateway.events.v1`, with a copy in the audit envelope on `scm.audit.events.v1` (category `AI`):
- `ModelCallCompleted`, `ModelCallFailed`, `ModelCallRefused`;
- `ModelRoutingChanged`, `ModelRoutingReset`;
- `BudgetChanged`, `BudgetOverrideGranted`, `BudgetThresholdReached`, `BudgetExhausted`.

Each database has its own outbox and relay. Events carry metadata only: agent, models, token counts, cost, hashes.

The evidence tables are append-only (triggers):
- `routing_decision`, `model_usage` and `model_response`;
- `reservation_event`, `usage_event`, `usage_component`, `rated_charge`, `charge_commitment`, `budget_charge` and
  `budget_alert`.

### Tenants (`background.py`)

The tenant sync follows `scm.platform.events.v1` (group `llm-gateway-tenant-sync`). A tenant that becomes ACTIVE gets
its catalog, deployments, `TENANT-DEFAULT` routing policy, price book and budgets. The local profile seeds ACME and
GLOBEX.

## Roles

| Role | May |
|---|---|
| `ai-agent` | call `POST /v1/messages`, nothing else |
| `ai-governance-admin`, `tenant-admin` | read; change models per agent, budgets, overrides |
| `ai-agent-operator`, `finance-analyst`, `tenant-viewer`, `auditor` | read |
| `platform-admin` | any tenant (`X-Tenant-Id`), may change |
| `platform-support` | any tenant (`X-Tenant-Id`), read only |

## API

### Messages API

| Endpoint | |
|---|---|
| `POST /v1/messages` | the Claude Messages API: same body, same responses, same streaming; errors in the API's shape |
| any other `/v1/*` | 404 `not_found_error` |
| `GET /actuator/health`, `GET /actuator/info` | public |

### Admin API (`/api/v1`, bearer token with audience `scm-llm-gateway`, RFC 9457 problems)

| Endpoint | |
|---|---|
| `GET /me` | roles, tenant, `canGovern` |
| `GET /tenants` | platform staff |
| `GET /dashboard` | calls today by status, tokens, month by model, tenant budget, agents, alerts, latest calls |
| `GET /models` | catalog, prices, deployments and circuit state |
| `GET /routing-policies` | every version |
| `GET /agents`, `GET /agents/{client}` | model, budgets, history, latest calls |
| `PUT /agents/{client}/model` `{model, reason}` | governors |
| `DELETE /agents/{client}/model` (`reason` in the body or query) | back to the tenant default |
| `GET /budgets` | tenant and agent periods, overrides, alerts, defaults |
| `PUT /budgets/tenant`, `PUT /budgets/agents/{client}` `{daily, monthly, reason}` | 409 `NO_CHANGE` when nothing changes |
| `POST /budgets/overrides` `{scope, agentClientId, period, extraUsd, hours, reason}` | 201 |
| `GET /requests?agent&status&model&page&size`, `GET /requests/{id}` | a call: routing, attempts, usage, errors, reservations, charges |

## POC shortcuts (documented on purpose)

- UI sessions live in memory: a restart signs everyone out.
- One provider attempt per call. No gateway-side retry or cross-provider failover; the circuit only skips a failing
  deployment.
- Tables kept for later, not written by this POC:
  - `model_entitlement`, `provider_quota`, `quota_reservation`;
  - `model_evaluation`, `model_approval`, `routing_override`, `model_retirement`, `provider_incident`;
  - `provider_invoice(_line)`, `cost_reconciliation(_line)`, `cost_export`, `usage_correction`.
- Token estimates before the call are deliberately high (about 1 token per 3 characters, 6000 per image) so the
  reservation stays a worst case.

## Code map

| File | |
|---|---|
| `main.py` | the app: Starlette for `/v1` and `/actuator`, Flask for the rest, start-up and workers |
| `proxy.py` | `POST /v1/messages` |
| `providers.py` | `AnthropicProvider` (official SDK), `SimulatedProvider`, `StreamMeter` |
| `models.py` | model specs, prices, worst case, usage items |
| `catalog.py` | catalog provisioning, routing, circuit, model changes |
| `budgets.py` | price book, budgets, reserve / settle / release / expire, limits, overrides |
| `queries.py` | read models for the API and the UI |
| `api.py`, `ui.py`, `templates/` | admin REST API and UI |
| `background.py` | tenant sync, provisioning, reservation sweeper |
| `db.py`, `migrations.py`, `outbox.py`, `security.py`, `config.py` | as in the other Phase 2 services |
| `db/gateway`, `db/cost` | migrations, generated by `tools/codegen/gen-llm-gateway-migrations.py` |
