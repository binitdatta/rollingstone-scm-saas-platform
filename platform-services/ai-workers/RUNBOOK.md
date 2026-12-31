# ai-workers - runbook

Port 7122, databases `scm_ai_inventory_db` (Kai), `scm_ai_procurement_db` (Riley), `scm_ai_fulfillment_db` (Morgan) and
`scm_ai_wave_db` (Quinn), created on the first start. Needs
MySQL, Keycloak, Kafka, supplier-service 7106, inventory-service 7111, purchase-order-service 7112, order-management-service 7114, warehouse-outbound-service 7115, mcp-gateway 7117, approval-inbox 7118, llm-gateway 7119 and agent-runtime 7120.

## 1. One-time: Keycloak

```bash
python3 tools/codegen/gen-ai-workers-realm-additions.py
python3 tools/codegen/gen-ai-workers-riley-realm-additions.py
python3 tools/codegen/gen-ai-workers-morgan-realm-additions.py
python3 tools/codegen/gen-ai-workers-quinn-realm-additions.py
python3 infrastructure/keycloak/render-realm.py
```

Keycloak console → realm **rollingstone-scm** → **Realm settings** → **Action** → **Partial import** →
`infrastructure/keycloak/generated/rollingstone-scm-ai-workers-additions.json`, tick every type, **Skip** → **Import**.
The result says 19 added.

Then the same with `rollingstone-scm-ai-workers-riley-additions.json`, but choose **Overwrite**: it also changes the
existing client `scm-mcp-gateway`, so that Riley may read suppliers. With **Skip** that change is lost and Riley cannot
compare suppliers.

Then `rollingstone-scm-ai-workers-morgan-additions.json` with **Skip**. The result says 6 added.

Last `rollingstone-scm-ai-workers-quinn-additions.json` with **Overwrite**. The result says 8 added, 2 overwritten: `scm-mcp-gateway` and
`scm-approval-inbox` may now also reach the warehouse. With **Skip** Quinn cannot see the waiting orders and no approved wave is released.

## 2. Start

```bash
tools/scm-services.sh start ai-workers
```

## 3. Use it

`docs/demo-runbook-steps.md`, section E for Kai, F for Riley, G for Morgan and H for Quinn.

## 4. Tests

```bash
cd platform-services/ai-workers && uv run pytest -q
tools/api-testing/run-ai-workers.sh                                    # Kai end to end
tools/api-testing/run-ai-workers-riley.sh                              # Riley end to end
tools/api-testing/run-ai-workers-morgan.sh                             # Morgan end to end
tools/api-testing/run-ai-workers-quinn.sh                              # Quinn end to end
python3 tools/api-testing/test-ai-workers-interruptions.py             # Kai: stops and starts services, about 2 minutes
python3 tools/api-testing/test-ai-workers-riley-interruptions.py       # Riley: the same
python3 tools/api-testing/test-ai-workers-morgan-interruptions.py      # Morgan: the same
python3 tools/api-testing/test-ai-workers-quinn-interruptions.py       # Quinn: the same, about 3 minutes
uv run --no-project --with websockets python tools/ui-testing/chrome-ai-workers.py          # Kai by clicks in real Chrome
uv run --no-project --with websockets python tools/ui-testing/chrome-ai-workers-riley.py    # Riley by clicks in real Chrome
uv run --no-project --with websockets python tools/ui-testing/chrome-ai-workers-morgan.py   # Morgan by clicks in real Chrome
uv run --no-project --with websockets python tools/ui-testing/chrome-ai-workers-quinn.py    # Quinn by clicks in real Chrome
python3 tools/ui-testing/crawl-every-service.py ai-workers             # every page as three users
```

The end-to-end tests need llm-gateway in SIMULATED mode and refuse to run otherwise. Run them one after the other:
they share the test facility DC-NJ. Riley's tests refuse to run while ACME has active reorder levels of its own,
and Quinn's while somebody else's urgent order waits at DC-CHI.

## 5. Troubleshooting

| Symptom | Cause, fix |
|---|---|
| "Client not found" at sign-in | The Keycloak import (step 1) is missing. |
| A case stays "found, not asked yet" | Open it: it says what it waits for (Kai paused, budget, daily limit, a stopped service). |
| Look now finds nothing | Only counts since **Counts and reconciliations since** and of at least the smallest difference are watched. |
| Riley: "Look now" finds nothing | Open **Reorder levels**: stock and orders are above the reorder point, a draft order covers it, or the item is quiet after a rejection. Saving the level ends the quiet time. |
| Riley's run says the gateway may not call supplier-service | The second Keycloak import (step 1) was done with **Skip**. Repeat it with **Overwrite**. |
| Morgan: "Look now" finds nothing | The order has all its stock, inventory is still answering, or nothing changed since its last case. |
| Quinn: "Look now" finds nothing | Every waiting order is on hold or in a wave, or no new order came since the last case. |
| Quinn's run says the gateway may not call warehouse-outbound-service, or an approved wave fails | The last Keycloak import (step 1) was done with **Skip**. Repeat it with **Overwrite**. |
| The advice reads "Simulated advice" | llm-gateway is in SIMULATED mode. |
