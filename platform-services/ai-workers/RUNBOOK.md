# ai-workers - runbook

Port 7122, database `scm_ai_inventory_db` (created on the first start). Needs MySQL, Keycloak, Kafka, inventory-service
7111, mcp-gateway 7117, approval-inbox 7118, llm-gateway 7119 and agent-runtime 7120.

## 1. One-time: Keycloak

```bash
python3 tools/codegen/gen-ai-workers-realm-additions.py
python3 infrastructure/keycloak/render-realm.py
```

Keycloak console → realm **rollingstone-scm** → **Realm settings** → **Action** → **Partial import** →
`infrastructure/keycloak/generated/rollingstone-scm-ai-workers-additions.json`, tick every type, **Skip** → **Import**.
The result says 19 added. Check: **Clients**, search `ai-workers`, shows 10.

## 2. Start

```bash
tools/scm-services.sh start ai-workers
```

## 3. Use it

`docs/demo-runbook-steps.md`, section E.

## 4. Tests

```bash
cd platform-services/ai-workers && uv run pytest -q
tools/api-testing/run-ai-workers.sh                                    # end to end, about 90 seconds
python3 tools/api-testing/test-ai-workers-interruptions.py             # stops and starts services, about 2 minutes
uv run --no-project --with websockets python tools/ui-testing/chrome-ai-workers.py     # a case by clicks in real Chrome
python3 tools/ui-testing/crawl-every-service.py ai-workers             # every page as two users
```

The three end-to-end tests need llm-gateway in SIMULATED mode and refuse to run otherwise. Run them one after the other:
they share the test facility DC-NJ.

## 5. Troubleshooting

| Symptom | Cause, fix |
|---|---|
| "Client not found" at sign-in | The Keycloak import (step 1) is missing. |
| A case stays "found, not asked yet" | Open it: it says what it waits for (Kai paused, budget, daily limit, a stopped service). |
| Look now finds nothing | Only counts since **Counts and reconciliations since** and of at least the smallest difference are watched. |
| The advice reads "Simulated advice" | llm-gateway is in SIMULATED mode. |
