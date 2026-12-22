# Local infrastructure

| Component | Runs as | Address | Set up with |
|---|---|---|---|
| MySQL 8.x | standalone install | `localhost:3306` | `mysql/setup-standalone.sh` |
| Keycloak 26.2.5 | standalone install | `http://localhost:8080` | `keycloak/render-realm.py`, then the admin console |
| Kafka 4.1 (KRaft) | Docker (`docker compose up -d`) | `localhost:9094` | nothing: each service creates its own topics, and auto-creation is off |

The complete setup of a new machine, step by step: [`docs/setup-runbook.md`](../docs/setup-runbook.md).

`.env` is git-ignored and is the **only** place secrets live. `python3 tools/setup/init-env.py` (from the repository
folder) creates it from `.env.example`: it asks for the MySQL login and the demo password and fills every other secret
with a random value (mode 600, values never printed). Run it again after a `git pull` to add new settings.
Docker Compose, the services (through `spring.config.import`), the setup scripts and the newman runner all read it.

## 1. MySQL: databases and accounts

```bash
./mysql/setup-standalone.sh        # asks for your MySQL admin (root) password; it is never stored
```

The script never drops anything. Re-running it re-syncs account passwords with `.env`. For each service it creates:
- one database, for example `scm_platform_db`;
- `<svc>_owner`, with DDL rights, used only by Flyway;
- `<svc>_app`, with SELECT/INSERT/UPDATE/DELETE only, used by the running service.

Both accounts are `REQUIRE SSL`. The tables themselves are created by each service's Flyway migration on its first
start, not by running `database/*.sql` by hand. If a database already has tables that Flyway did not create, the script
warns you, because the service will refuse to start against it.

## 2. Keycloak: realm `rollingstone-scm`

`keycloak/realm/rollingstone-scm-realm.json` is a **template** under version control. Its client secrets and demo
password are `${SCM_*}` placeholders. Render the importable file with the real values from `.env`:

```bash
python3 keycloak/render-realm.py
# -> keycloak/generated/rollingstone-scm-realm.json  (chmod 600, git-ignored: it contains secrets, never commit it)
```

To import it:
1. Open http://localhost:8080/admin.
2. Use the realm dropdown and choose **Create realm**.
3. Click **Browse…**, pick the generated file, and click **Create**.

This was verified on a fresh Keycloak 26.2.5:
- the import returns 201;
- all 5 machine clients get tokens with the right `roles`, `tenant_id` and audience;
- all 5 demo users log in with code + PKCE;
- the password grant, requests without PKCE, and unknown redirect URIs are refused.

To change the realm later, edit the template and apply the same change in the admin console. Alternatively, delete the
realm, render the file again and re-import it.

What the realm contains:
- **Account policy:**
  - Passwords need 12+ characters with upper case, lower case, a digit and a special character, and cannot match the username or email.
  - The last 5 passwords cannot be reused.
  - Brute-force detection is on. Self-registration and password reset are off.
- **Tokens:** access tokens last 5 minutes. Refresh-token rotation is on, and admin and login events are recorded.
- **Claims every service relies on**, from client scope `scm-claims`:
  - `roles` (flat list of realm roles)
  - `tenant_id`
  - `organization_ids`
  - `facility_ids`
- **Audience:** each service gets its own scope, such as `aud-scm-platform-service`. A token for one service is not accepted by another.
- **Clients:**
  - `scm-platform-web`: the confidential UI client (authorization code + PKCE S256, exact redirect URIs on `localhost:7101`).
  - `scm-platform-service`: audience only, no flows.
  - `scm-test-*`: client_credentials only, used by Postman and newman.
  - No client allows the password grant.
- **Demo users** (password = `SCM_DEMO_USER_PASSWORD`):
  - `platform.admin`, `platform.support`
  - `acme.admin`, `acme.viewer`
  - `globex.admin`

## 3. Kafka

```bash
docker compose up -d && docker compose ps     # scm-kafka should become "healthy"
```
