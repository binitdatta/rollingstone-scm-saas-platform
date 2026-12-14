# Runbook: platform-management-service (local)

How to set up, start, check, stop and troubleshoot the service on a developer machine. All commands run from the
repository root (`rollingstone-scm-saas-platform/`) unless a step says otherwise.

| What | Where | Notes |
|---|---|---|
| The service (UI + REST) | http://localhost:7101 | Always use `localhost`, not `127.0.0.1`: Keycloak accepts only the exact registered redirect URI |
| MySQL 8.x | `localhost:3306` | Standalone install, not Docker |
| Keycloak 26.2.5 | http://localhost:8080 | Standalone install, realm `rollingstone-scm` |
| Kafka | `localhost:9094` | Docker, `infrastructure/docker-compose.yml` |
| Secrets | `infrastructure/.env` | The only place they live. Never commit it, never paste it into chat or tickets. |

**Prerequisites:**
- Java 21
- Maven 3.9+
- Docker, needed for Kafka and for `mvn verify`
- Python 3
- Node.js, only for the Postman/newman run

---

## 1. One-time setup

Do these once per machine. Each step can be safely repeated.

### 1.1 Secrets

`infrastructure/.env` must exist with every key in `infrastructure/.env.example` filled in, and permissions `600`.

```bash
ls -l infrastructure/.env                  # expect -rw-------
```

### 1.2 MySQL databases and accounts

```bash
cd infrastructure && ./mysql/setup-standalone.sh && cd ..
```

It asks for your MySQL **root** password and does not store it. It creates:
- `scm_platform_db`;
- the Flyway account `scm_platform_owner`;
- the application account `scm_platform_app`, with SELECT/INSERT/UPDATE/DELETE only.

Both accounts must use TLS. Do **not** create the tables by running `database/scm_platform_db.sql`: the service's Flyway
migration creates them on first start. The script warns you if it finds tables that Flyway did not create.

Expected result: a table listing `scm_platform_db` with `tables = 0` on first run.

### 1.3 Keycloak realm

```bash
python3 infrastructure/keycloak/render-realm.py
```

Then import the generated file:
1. Open http://localhost:8080/admin and use the realm dropdown to choose **Create realm**.
2. Click **Browse…** and pick `infrastructure/keycloak/generated/rollingstone-scm-realm.json`.
3. Click **Create**.

Skip this step if the realm `rollingstone-scm` already exists. Check with:

```bash
curl -s -o /dev/null -w '%{http_code}\n' http://localhost:8080/realms/rollingstone-scm   # expect 200
```

### 1.4 Test tooling (for the Postman run only)

```bash
cd tools/api-testing && npm install && cd ../..
```

---

## 2. Start

### 2.1 Check that MySQL and Keycloak are up

```bash
nc -z localhost 3306 && echo "MySQL up"
curl -s -o /dev/null -w 'Keycloak realm: %{http_code}\n' http://localhost:8080/realms/rollingstone-scm
```

Start them the way you normally do if either is down. The service will not start without both.

### 2.2 Start Kafka

```bash
cd infrastructure && docker compose up -d && docker compose ps && cd ..
```

Wait until `scm-kafka` shows `(healthy)`, which takes about 20 s on a cold start.

### 2.3 Build and start the service

```bash
cd platform-services/platform-management-service
mvn -q -DskipTests package
java -jar target/platform-management-service-1.0.0-SNAPSHOT.jar
```

The service reads `infrastructure/.env` through a relative path, so start it **from this folder**. Started anywhere else,
it fails with a missing-password error unless you set `SCM_ENV_FILE=/absolute/path/to/infrastructure/.env`.

A healthy start logs, in this order:
- **First start:** Flyway applies the migration `1 - baseline platform schema` and the seed `dev seed data`. On later starts it logs `Schema "scm_platform_db" is up to date`.
- `Tomcat started on port 7101`
- `Started PlatformManagementApplication in ... seconds`

The default profile `local` loads the demo data: 21 modules, 3 plans, and the tenants ACME, GLOBEX and INITECH. To start
without demo data, add `--spring.profiles.active=nodemo`.

Overrides, if your servers are somewhere else:

| Variable | Default |
|---|---|
| `SCM_MYSQL_HOST` / `SCM_MYSQL_PORT` | `localhost` / `3306` |
| `SCM_KEYCLOAK_ISSUER` | `http://localhost:8080/realms/rollingstone-scm` |
| `SCM_KAFKA_BOOTSTRAP` | `localhost:9094` |

---

## 3. Check that it works

Run these from a second terminal.

### 3.1 Health

```bash
curl -s http://localhost:7101/actuator/health/readiness      # expect {"status":"UP"}
```

### 3.2 Browser sign-in

Open http://localhost:7101, click **Sign in with Keycloak**, and log in as `platform.admin`. The password is
`SCM_DEMO_USER_PASSWORD` in `.env`.

Expected:
- The dashboard shows **Platform staff view**.
- **Tenants** lists ACME, GLOBEX and INITECH.

Then sign out from the user menu, sign in as `acme.admin`, and check:
- Only ACME is visible.
- The **Operations** menu is absent.

| User | Sees |
|---|---|
| `platform.admin` | everything, can create and change tenants |
| `platform.support` | everything, read-only, plus the outbox monitor |
| `acme.admin` / `globex.admin` | own tenant only, can manage organizations and settings |
| `acme.viewer` | own tenant only, read-only |

### 3.3 One API call with a real token

```bash
ENV_FILE=infrastructure/.env
SECRET=$(grep '^SCM_TEST_PLATFORM_ADMIN_SECRET=' "$ENV_FILE" | cut -d= -f2-)
TOKEN=$(curl -s http://localhost:8080/realms/rollingstone-scm/protocol/openid-connect/token \
  -d grant_type=client_credentials -d client_id=scm-test-platform-admin --data-urlencode "client_secret=$SECRET" \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["access_token"])')
curl -s -H "Authorization: Bearer $TOKEN" http://localhost:7101/api/v1/tenants/stats; echo
unset SECRET TOKEN
```

Expected: JSON counts by status. Without the header you get a `401` problem+json.

### 3.4 Full API regression (Postman via newman)

```bash
./tools/api-testing/run-platform-management.sh
```

Expected: `assertions 187, failed 0`. The HTML report is written to `tools/api-testing/reports/platform-management-service.html`.

Each run creates and then decommissions one new tenant (`WAYNE-…`), so runs never collide.

### 3.5 Automated test suite (does not need the running service)

```bash
cd platform-services/platform-management-service && mvn verify
```

Expected: `Tests run: 63, Failures: 0`. It starts its own throwaway MySQL 8.4 and Kafka containers and touches neither
your MySQL nor your Keycloak.

---

## 4. Stop

| What | How |
|---|---|
| Service | `Ctrl+C` in its terminal. It shuts down gracefully, finishing in-flight requests for up to 20 s. |
| Kafka | `cd infrastructure && docker compose stop`. Data is kept; `docker compose down -v` deletes it. |
| MySQL, Keycloak | Leave them running, or stop them your usual way. |

Lifecycle jobs and outbox events are durable. If the service stops mid-job, the job is picked up again after the next
start: jobs stuck in RUNNING for 10 minutes are re-queued.

---

## 5. Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| `Access denied for user 'scm_platform_owner'` or `'scm_platform_app'` at startup | Accounts not created, or `.env` passwords changed since | Re-run `./mysql/setup-standalone.sh`, which also re-syncs passwords |
| `Found non-empty schema(s) scm_platform_db but no schema history table` | Tables created by running `database/scm_platform_db.sql` by hand | If the data is disposable, run `DROP DATABASE scm_platform_db;`, re-run the setup script and start again |
| `Validate failed: Migrations have failed validation` | A migration file already applied was edited | Never edit an applied migration. Add a new `V2__…` instead. |
| `Unable to resolve the Configuration with the provided Issuer` | Keycloak is down, or realm `rollingstone-scm` is missing | Steps 2.1 and 1.3 |
| `Port 7101 was already in use` | Another copy is running | `lsof -nP -iTCP:7101 -sTCP:LISTEN` to find it, then stop that process |
| Keycloak says **Invalid parameter: redirect_uri** | App opened as `127.0.0.1:7101` or another port | Use http://localhost:7101 |
| API returns 401 with a token | Token expired (5 min), from another realm or Keycloak, or for another audience | Request a fresh token from `localhost:8080`, realm `rollingstone-scm` |
| API returns 404 for a tenant that exists | Tenant isolation: the caller's `tenant_id` is a different tenant | Expected behaviour. Use a platform user or that tenant's user. |
| Outbox events stay `PENDING` (Operations → Outbox) | Kafka is down | Start Kafka (step 2.2). The relay retries with back-off, so nothing is lost. After 10 failed attempts an event is `FAILED`; `platform.admin` can press **Retry**. |
| Login works but pages show 403 | The user lacks the role for that page | Check the user's roles at http://localhost:7101/ui/me |

Logs go to the console. Every line carries `[platform-management-service,<correlationId>]`. Every HTTP response returns
the same id in `X-Correlation-Id`, so you can find the log lines for one request.
