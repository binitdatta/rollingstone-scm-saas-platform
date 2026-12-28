# ai-audit - runbook

Port 7121, database `scm_ai_audit_db` (created on the first start). Needs MySQL, Keycloak, Kafka, and for anything to
see: agent-runtime 7120, llm-gateway 7119, mcp-gateway 7117 and approval-inbox 7118 producing AI events. audit-service
7102 receives the verifications and anchors.

## 1. One-time: add ai-audit's clients to Keycloak

```bash
python3 tools/codegen/gen-ai-audit-realm-additions.py   # writes the additions; adds the secrets and SCM_AI_AUDIT_ANCHOR_KEY to infrastructure/.env
python3 infrastructure/keycloak/render-realm.py         # writes infrastructure/keycloak/generated/rollingstone-scm-ai-audit-additions.json
```

Keycloak console → realm **rollingstone-scm** → **Realm settings** → **Action** → **Partial import** → choose
`infrastructure/keycloak/generated/rollingstone-scm-ai-audit-additions.json`, tick every resource type, **If a resource
exists: Skip** → **Import**. The result says 18 added: `scm-ai-audit`, `scm-ai-audit-web` and 8 `scm-test-aiaudit-*`
clients with their service-account users.

The demo people already exist: `acme.auditor`, `acme.ai.governor`, `acme.ai.operator`, `acme.admin`, `security.admin`,
`platform.admin`, `platform.support`.

## 2. Start

```bash
tools/scm-services.sh start ai-audit     # creates .venv with uv sync the first time
tools/scm-services.sh logs ai-audit
```

The first start creates the database, runs V1-V3 and the dev tenants, and reads `scm.audit.events.v1` from the
beginning. Within a minute the AI history on the topic is evidence: **Tenants** (as `security.admin`) shows the intake
counts (kept, ignored, duplicate, rejected).

Settings (all optional): `SCM_AI_AUDIT_PORT` (7121), `SCM_AI_AUDIT_ANCHOR_HOUR_UTC` (6),
`SCM_AI_AUDIT_INTAKE_ENABLED`, `SCM_AI_AUDIT_ANCHOR_ENABLED`, `SCM_TENANT_SYNC_ENABLED`, `SCM_OUTBOX_RELAY_ENABLED`
(all true).

## 3. Use it (the demo path)

1. <http://localhost:7121> → **Sign in with Keycloak** as `acme.auditor`.
2. In agent-runtime (7120) give an AI employee a task (any scripted demo). Back here, **AI runs**: it is at the top
   within seconds.
3. Open it: the timeline across the services, the Claude and tool calls, any refusal, the proposal and decision, what
   changed in the business. Click any evidence row: the event as received, its hash recomputed, its place in the chain.
4. **Integrity** → **Verify the whole chain now**, then **Anchor the head now**.
5. audit-service (7102): source service `ai-audit` → **AiEvidenceChainAnchored** holds the same entry and hash.

## 4. Tests

```bash
cd platform-services/ai-audit && uv run pytest -q          # 20 tests, own databases scm_ai_audit_pytest_db / _web_db, no Kafka
python3 tools/api-testing/builders/build-ai-audit-collection.py
tools/api-testing/run-ai-audit.sh                             # newman, end to end; report: tools/api-testing/reports/ai-audit.html
```

The pytest tests include tampering: on their own test database they remove the append-only triggers, change a refused
tool call into a success, rewrite a hash, delete a chain entry and move an anchor, and check that Verify names each
change. The newman run gives two scripted tasks in agent-runtime (no Claude cost while llm-gateway is not live),
follows them into ai-audit, verifies, anchors, and checks the anchor in audit-service. It only ever adds evidence.

## 5. UI check

```bash
python3 tools/ui-testing/crawl-ai-audit-ui.py                                   # acme.auditor, every page
python3 tools/ui-testing/crawl-ai-audit-ui.py --user acme.ai.operator           # reads; no Verify / Anchor buttons
python3 tools/ui-testing/crawl-ai-audit-ui.py --user platform.support --tenant GLOBEX
python3 tools/ui-testing/crawl-ai-audit-ui.py --user acme.viewer --forbidden    # no ai-audit role: 403
python3 tools/ui-testing/crawl-ai-audit-ui.py --forms                           # also presses Verify and Anchor
```

## 6. Troubleshooting

| Symptom | Cause, fix |
|---|---|
| A run is missing | Is the intake running (**Tenants**, or `/actuator/health` → `evidenceIntake`)? Is Kafka up? A tenant not registered yet waits up to 10 minutes, then is counted as *rejected* (log: "passed over"). |
| Verification FAILED | Evidence was changed outside the service. Open the check: each issue names the entry. Do not "repair" the rows: the check is the record. |
| Anchor answers 409 `NOTHING_NEW` | The head is already anchored; it anchors again once new evidence arrives. |
| Anchor signature issues after changing `SCM_AI_AUDIT_ANCHOR_KEY` | Earlier anchors were signed with the old key. Keep the key; rotating it needs a re-signing step that the POC does not have. |
| Sign-in loops or 401 | The `scm-ai-audit-web` client is missing in Keycloak (step 1), or its secret in `.env` differs from Keycloak's. |
| Start says "Duplicate column" or "table exists" | `scm_ai_audit_db` was created by hand from an older `database/scm_ai_audit_db.sql`. Drop it; the service creates it. |
