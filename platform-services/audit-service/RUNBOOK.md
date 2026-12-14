# audit-service - runbook

Port **7102**. Database **scm_audit_db** (created on first start). Needs MySQL 3306, Keycloak 8080, Kafka 9094.

## 1. One-time: add the audit clients and users to Keycloak

The audit service needs new clients (`scm-audit-web`, `scm-audit-collector`, test clients), the role `audit-writer`
and two demo users (`security.admin`, `acme.auditor`). Your existing realm is not changed otherwise.

```bash
python3 infrastructure/keycloak/render-realm.py
```

This writes `infrastructure/keycloak/generated/rollingstone-scm-audit-additions.json` (secrets from `infrastructure/.env`).

Keycloak admin console → realm **rollingstone-scm** → **Realm settings** → **Action** (top right) → **Partial import**
→ Browse the file above → *If a resource exists*: **Skip** → **Import**. Expect: 11 clients, 11 users, 2 groups, 1 role added.

## 2. Start

```bash
cd platform-services/audit-service
mvn -q -DskipTests package
java -jar target/audit-service-1.0.0-SNAPSHOT.jar
```

Start it from this folder (it reads `../../infrastructure/.env`). A healthy first start logs:

- Flyway: `Successfully applied 3 migrations to schema scm_audit_db` (baseline schema, append-only triggers, default retention policies)
- `audit-ingestion: partitions assigned: [...]` three times (3 consumers × 6 audit partitions + the platform topic)
- `Started AuditServiceApplication`

On first start it reads every event already on `scm.platform.events.v1`, so the platform service's history appears in the trail.

## 3. Use it

- UI: http://localhost:7102 - sign in as `security.admin` (password `SCM_DEMO_USER_PASSWORD` in `infrastructure/.env`)
- Intern guide: http://localhost:7102/ui/guide
- API docs: http://localhost:7102/swagger-ui.html

## 4. API tests

```bash
tools/api-testing/run-audit-service.sh
```

Report: `tools/api-testing/reports/audit-service.html`.

## 5. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `Keycloak event collection failed: 401 ... invalid_client` | Step 1 not done, or `.env` changed after the import |
| Token request for a `scm-test-audit-*` client returns 401 | Same: import the additions file |
| UI login: `Invalid parameter: redirect_uri` | `scm-audit-web` missing in Keycloak (step 1) |
| `Port 7102 was already in use` | Another copy is running: `lsof -nP -iTCP:7102 -sTCP:LISTEN` |
| A message is parked under *Operations → Lag & parked messages* | The producer sent something that breaks the contract; fix the producer, then **Retry**, or **Discard** with a reason |
| `ERROR 1644 ... append-only` in MySQL | Working as designed: evidence rows cannot be updated or deleted |
