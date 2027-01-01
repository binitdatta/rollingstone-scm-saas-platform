# Rollingstone SCM: setup runbook (macOS and Linux)

From an empty machine to all 23 services running with the ACME demo data, in eight steps. Each step ends with a check:
do not go on until it passes.

| Step | What | Time |
|---|---|---|
| 1 | Clone the repository | 1 min |
| 2 | Install the tools | 15-30 min |
| 3 | Create infrastructure/.env, then the Keycloak realm and its 24 partial imports | 15 min |
| 4 | MySQL 8.x: the login the services use (the services create their own databases) | 5 min |
| 5 | Start Kafka in Docker | 2 min |
| 6 | Build and start the 17 Spring Boot services | 10-20 min the first time |
| 7 | Start mcp-gateway, the Python process that hosts the three MCP servers | 2 min |
| 8 | Start the other five Python services (approval-inbox, llm-gateway, agent-runtime, ai-audit, ai-workers) and their Flask UIs | 3 min |

What runs where:

| Component | Runs as | Address |
|---|---|---|
| MySQL 8.x | installed on the machine | `localhost:3306` |
| Keycloak 26.2.5 | installed on the machine | <http://localhost:8080> |
| Kafka 4.1 | Docker container `scm-kafka` | `localhost:9094` |
| 17 Spring Boot services, each with its own UI (Thymeleaf) | Java 21 processes | ports 7100-7116 |
| 6 Python services, each with its own UI (Flask) | Python 3.12 processes | ports 7117-7122 |

All commands are typed in a terminal, from the repository folder unless a step says otherwise.

---

## 1. Clone the repository

```bash
git clone https://github.com/binitdatta/rollingstone-scm-saas-platform.git
cd rollingstone-scm-saas-platform
```

Check: `ls` shows `platform-services`, `infrastructure`, `tools`, `docs`.

---

## 2. Install the tools

| Tool | Version | Used for |
|---|---|---|
| Git | any recent | step 1 |
| JDK | 21 | the Spring Boot services and Keycloak |
| Maven | 3.9 or newer | building the Spring Boot services |
| uv | recent | the Python services (it installs Python 3.12 by itself) |
| MySQL server and client | 8.x (8.0, 8.4; not 9.x) | the databases |
| Keycloak | 26.2.5 | sign-in for people, services and AI agents |
| Docker | Docker Desktop (macOS) or Docker Engine with the Compose plugin (Linux) | Kafka |
| curl, lsof, Python 3 | any | the setup scripts and `tools/scm-services.sh` |
| Node.js and npm | 20 or newer | optional: the API tests (newman) |

### macOS (Homebrew)

```bash
brew install git openjdk@21 maven mysql@8.4 node
brew install --cask docker
curl -LsSf https://astral.sh/uv/install.sh | sh
```

Make Java 21 and MySQL 8.4 the ones on the PATH (Homebrew installs both "keg-only"):

```bash
echo 'export PATH="$(brew --prefix openjdk@21)/bin:$(brew --prefix mysql@8.4)/bin:$HOME/.local/bin:$PATH"' >> ~/.zshrc
source ~/.zshrc
```

### Linux (Ubuntu 22.04 / 24.04; other distributions: the same packages under their names)

```bash
sudo apt update
sudo apt install -y git openjdk-21-jdk maven mysql-server mysql-client curl lsof python3 unzip
curl -LsSf https://astral.sh/uv/install.sh | sh
```

Docker Engine and the Compose plugin: follow <https://docs.docker.com/engine/install/ubuntu/>, then let your user run
Docker without sudo: `sudo usermod -aG docker $USER` and sign out and in again. Node.js (optional): `sudo apt install -y nodejs npm`.

### Keycloak 26.2.5 (both systems)

Keycloak is a zip file; put it outside the repository, for example in your home folder:

```bash
cd ~
curl -LO https://github.com/keycloak/keycloak/releases/download/26.2.5/keycloak-26.2.5.zip
unzip keycloak-26.2.5.zip
```

Check every tool:

```bash
java -version          # 21
mvn -v                 # 3.9.x, and "Java version: 21"
uv --version
mysql --version        # 8.x
docker compose version
ls ~/keycloak-26.2.5/bin/kc.sh
```

---

## 3. Settings, then Keycloak

### 3.1 Start MySQL and give its admin login a password

The services connect to MySQL over TCP with a user name and password, so the admin login needs a password.

**macOS:**

```bash
brew services start mysql@8.4
mysql -u root -e "ALTER USER 'root'@'localhost' IDENTIFIED BY 'choose-a-strong-password'"
```

**Linux** (Ubuntu's root logs in through the system account at first, hence `sudo`):

```bash
sudo systemctl enable --now mysql
sudo mysql -e "ALTER USER 'root'@'localhost' IDENTIFIED WITH caching_sha2_password BY 'choose-a-strong-password'"
```

If root already has a password, skip the `ALTER USER`.

Check: `mysql -u root -p -h 127.0.0.1 -e "SELECT VERSION(), @@have_ssl"` asks for the password, then shows `8.x` and
`YES`. MySQL 8 creates its TLS certificates by itself, and the services require TLS.

### 3.2 Create infrastructure/.env

`infrastructure/.env` is the only place secrets live. It is git-ignored: never commit it. One script creates it:

```bash
python3 tools/setup/init-env.py
```

It asks three things, with hidden typing for the passwords:
1. **The MySQL login for the services**: press Enter for `root`.
2. **Its password**: the one from 3.1.
3. **The demo people's password**: every demo user (`acme.buyer`, `acme.ai.operator`, ...) signs in with it. The
   realm's policy needs 12 or more characters with upper case, lower case, a digit and a special character.
   Remember it.

It then fills the other 312 settings (Keycloak client secrets) with new random values and writes the file with
mode 600. It never prints a value.

Check: `python3 tools/setup/init-env.py --check` says `315 of 315 settings are set`.

After a later `git pull`, run `python3 tools/setup/init-env.py` again: it only adds the settings a newer version needs
and never changes a value that is already set.

### 3.3 Start Keycloak

In a second terminal (Keycloak keeps running in it), choose an admin name and password for the Keycloak console:

```bash
cd ~/keycloak-26.2.5
KC_BOOTSTRAP_ADMIN_USERNAME=admin KC_BOOTSTRAP_ADMIN_PASSWORD='choose-an-admin-password' bin/kc.sh start-dev --http-port=8080
```

The bootstrap admin is created on the very first start only. `start-dev` keeps Keycloak's data in its own `data`
folder; to start it again later, the same command without the two variables is enough.

Check: <http://localhost:8080/admin> shows the sign-in page; sign in with that admin.

### 3.4 Render the importable realm files

Back in the first terminal, in the repository folder:

```bash
python3 infrastructure/keycloak/render-realm.py
```

It writes 26 files to `infrastructure/keycloak/generated/`, with the secrets from `.env` filled in (mode 600,
git-ignored: never commit them). Check: the last line names `rollingstone-scm-ai-workers-quinn-additions.json`, and
`ls infrastructure/keycloak/generated | wc -l` shows `26`.

### 3.5 Create the realm

In the Keycloak console (<http://localhost:8080/admin>):
1. Open the realm dropdown at the top left and click **Create realm**.
2. **Browse...** and choose `infrastructure/keycloak/generated/rollingstone-scm-realm.json`.
3. Click **Create**. The realm `rollingstone-scm` opens.

### 3.6 Import the 24 partial files, one by one, in this order

For each file in the table: with the realm **rollingstone-scm** selected, go to **Realm settings**, click **Action**
(top right), **Partial import**, **Browse...** and choose the file from `infrastructure/keycloak/generated/`. Tick
**every** resource type the dialog offers (users, clients, groups, roles), set **If a resource exists** to **Skip**,
and click **Import**. Only for file 23 choose **Overwrite**.

| # | File | The result says |
|---|---|---|
| 1 | `rollingstone-scm-audit-additions.json` | 0 added, everything skipped: the base realm already has these |
| 2 | `rollingstone-scm-gateway-additions.json` | 0 added, everything skipped |
| 3 | `rollingstone-scm-reference-additions.json` | 0 added, everything skipped |
| 4 | `rollingstone-scm-enterprise-additions.json` | 0 added, everything skipped |
| 5 | `rollingstone-scm-item-additions.json` | 0 added, everything skipped |
| 6 | `rollingstone-scm-supplier-additions.json` | 0 added, everything skipped |
| 7 | `rollingstone-scm-warehouse-additions.json` | 0 added, everything skipped |
| 8 | `rollingstone-scm-customer-additions.json` | 0 added, everything skipped |
| 9 | `rollingstone-scm-carrier-additions.json` | 0 added, everything skipped |
| 10 | `rollingstone-scm-store-additions.json` | 0 added, everything skipped |
| 11 | `rollingstone-scm-inventory-additions.json` | 41 added |
| 12 | `rollingstone-scm-purchase-order-additions.json` | 40 added |
| 13 | `rollingstone-scm-inbound-additions.json` | 36 added |
| 14 | `rollingstone-scm-order-management-additions.json` | 34 added |
| 15 | `rollingstone-scm-warehouse-outbound-additions.json` | 32 added |
| 16 | `rollingstone-scm-shipping-additions.json` | 23 added |
| 17 | `rollingstone-scm-mcp-gateway-additions.json` | 32 added: the AI employees' identities |
| 18 | `rollingstone-scm-approval-inbox-additions.json` | 26 added |
| 19 | `rollingstone-scm-llm-gateway-additions.json` | 28 added |
| 20 | `rollingstone-scm-agent-runtime-additions.json` | 22 added, 8 skipped (the AI employees from file 17) |
| 21 | `rollingstone-scm-ai-audit-additions.json` | 18 added |
| 22 | `rollingstone-scm-ai-workers-additions.json` | 19 added |
| 23 | `rollingstone-scm-ai-workers-riley-additions.json`, with **Overwrite** | 6 added, 1 overwritten (the gateway may now read suppliers for Riley) |
| 24 | `rollingstone-scm-ai-workers-morgan-additions.json`, with **Skip** | 6 added |
| 25 | `rollingstone-scm-ai-workers-quinn-additions.json`, with **Overwrite** | 8 added, 2 overwritten (the gateway and the inbox may now reach the warehouse for Quinn) |

Files 1-10 are kept so that a realm created from an older base file still gets everything. The order matters for
files 17-25.

Check: **Clients** in realm rollingstone-scm lists `scm-agent-acme-buyer`, and **Users** finds `acme.ai.operator`.

---

## 4. MySQL: the databases

Nothing to import. On a developer machine every service runs with the `local` profile and connects with the login
from step 3.2. On its first start each service creates its own database (for example `scm_purchase_order_db`), then
its migrations (Flyway for the Spring Boot services, the built-in migrator for the Python services) create the tables,
the append-only triggers and the ACME and GLOBEX demo data.

Do **not** run the files in `database/` by hand: they are the schema designs the migrations were built from, and a
service refuses to start on a database whose tables its migrations did not create.

The one requirement is the login: it must be able to create databases, tables and triggers. With binary logging on
(the MySQL 8 default) creating a trigger needs an admin login, which is why step 3.2 uses root. (A narrower login
needs `log_bin_trust_function_creators=1` in the MySQL server settings; this setup has not been tested with one.)

Check after step 6: `mysql -u root -p -h 127.0.0.1 -e "SHOW DATABASES LIKE 'scm\_%'"` lists the services' databases.

---

## 5. Kafka in Docker

Start Docker first (macOS: open Docker Desktop and wait until it says it is running; Linux:
`sudo systemctl start docker`). Then:

```bash
cd infrastructure
docker compose up -d
docker compose ps
cd ..
```

Check: `scm-kafka` shows `healthy` (it takes up to a minute; run `docker compose ps` again). Kafka listens on
`localhost:9094`; each service creates its own topics.

---

## 6. The Spring Boot services

Build the 17 jars and the four Python environments once (the first build downloads the dependencies):

```bash
tools/scm-services.sh build
```

Check: every line ends with `built` or `virtual environment in sync`.

Start the 17 Spring Boot services. The script starts them in dependency order (platform and audit first), runs each
from its own folder, writes `logs/<service>.log` and waits until each one reports healthy:

```bash
tools/scm-services.sh start platform audit gateway reference enterprise item supplier warehouse customer carrier store inventory purchase-order inbound order-management warehouse-outbound shipping
```

Check: the script ends with `All requested services are UP.` Open <http://localhost:7101>, click **Sign in**, and sign
in as `acme.admin` with the demo password.

| Port | Service | Port | Service |
|---|---|---|---|
| 7100 | api-gateway | 7109 | carrier-master-service |
| 7101 | platform-management-service | 7110 | store-master-service |
| 7102 | audit-service | 7111 | inventory-service |
| 7103 | reference-data-service | 7112 | purchase-order-service |
| 7104 | enterprise-service | 7113 | inbound-service |
| 7105 | item-service | 7114 | order-management-service |
| 7106 | supplier-service | 7115 | warehouse-outbound-service |
| 7107 | warehouse-config-service | 7116 | shipping-service |
| 7108 | customer-master-service | | |

---

## 7. The MCP servers: mcp-gateway

The three MCP servers (`/mcp/inventory`, `/mcp/orders`, `/mcp/procurement`) are not separate programs: they run inside
**mcp-gateway**, the single door through which AI agents reach the business services. One process on port 7117 hosts
them, the gateway's REST API and its Flask UI.

```bash
tools/scm-services.sh start mcp-gateway
```

Check: `UP`, and <http://localhost:7117> signed in as `acme.ai.governor` shows **Servers & tools** with the three
servers.

---

## 8. The Python services and their Flask UIs

Each Python service serves its own UI from the same process (Flask, under Starlette and uvicorn):

| Port | Service | Its UI is for |
|---|---|---|
| 7117 | mcp-gateway (step 7) | tools, grants, tool calls, proposals |
| 7118 | approval-inbox | people approving what AI agents propose |
| 7119 | llm-gateway | Claude calls, models, budgets and cost |
| 7120 | agent-runtime | the AI employees: chat, live runs, governance |
| 7121 | ai-audit | tamper-evident evidence of every AI run: timeline, Claude and tool calls, refusals, the hash chain |
| 7122 | ai-workers | the cases AI employees work on by themselves: Kai and the stock differences, Riley and the shortages, Morgan and the orders that wait for stock, Quinn and the orders that wait to be picked |

```bash
tools/scm-services.sh start approval-inbox llm-gateway agent-runtime ai-audit ai-workers
```

Check: <http://localhost:7120>, signed in as `acme.ai.operator`, shows Riley, Morgan, Kai and Quinn, each with identity check
**HEALTHY**.
And <http://localhost:7121>, signed in as `acme.auditor`, shows **Overview** with the AI evidence chain. On its first start
ai-audit reads the whole audit topic, so the AI runs that already happened appear within a minute.
And <http://localhost:7122>, signed in as `acme.controller`, shows **Overview** with Kai and the button **Look now**;
signed in as `acme.buyer`, it shows Riley and **Reorder levels**.

llm-gateway starts in **simulated** mode: the AI employees' thinking is a free stand-in, and the chat pages offer
scripted demos. Live Claude needs a Claude Console sign-in and costs money per call; see `platform-services/llm-gateway/RUNBOOK.md`.

---

## Everything at once, after the first time

```bash
tools/scm-services.sh status         # MySQL, Keycloak, Kafka and every service: port, pid, health
tools/scm-services.sh start          # starts whatever is not running (Kafka too, through Docker)
tools/scm-services.sh stop           # stops what the script started
tools/scm-services.sh logs agent-runtime
```

MySQL and Keycloak are only checked by the script, never started: start them as in steps 3.1 and 3.3.

Then demo the system with `docs/demo-runbook.md`, clicks only.

## Optional: the automated tests

```bash
cd tools/api-testing && npm install && cd ../..
tools/api-testing/run-agent-runtime.sh          # one service's API tests; there is a run-<service>.sh per service
tools/run-demo.sh                               # the procure-to-ship demo through the APIs
python3 tools/api-testing/check-security.py     # tries to get past the doors of all 23 services
python3 tools/api-testing/check-bad-requests.py # thousands of wrong requests: each must be answered as the caller's mistake
python3 tools/api-testing/test-same-request-together.py  # the same request eight times at once: one record
python3 tools/api-testing/test-waves-together.py     # several people plan and release waves at once; stops inventory for a moment
uv run --no-project --with websockets python tools/ui-testing/chrome-waves.py   # the wave pages by clicks in real Chrome
tools/api-testing/run-returns.sh                     # customer returns: ships an order, then returns it
python3 tools/api-testing/test-returns.py            # returns from the shipped order to the refund, and many at once
python3 tools/api-testing/test-serial-numbers.py     # serial numbers from the pick to the return; pauses inventory for some seconds
uv run --no-project --with websockets python tools/ui-testing/chrome-serial-numbers.py   # the same by clicks in real Chrome
tools/api-testing/run-transportation.sh              # truck loads, from the plan to the paid invoice
python3 tools/api-testing/test-transport.py          # the same with two stops, damage and two planners at once
python3 tools/api-testing/test-transport-failures.py # trucks while carrier-master, enterprise or orders are stopped for a moment
uv run --no-project --with websockets python tools/ui-testing/chrome-transport.py   # the load pages by clicks in real Chrome
python3 tools/api-testing/test-returns-failures.py   # returns with inventory and customer-master stopped for a moment
uv run --no-project --with websockets python tools/ui-testing/chrome-returns.py   # the return pages by clicks in real Chrome
python3 tools/api-testing/test-load-and-failure.py   # many at once; stops inventory, orders and Kafka, so only when nobody works
U="uv run --no-project --with websockets python tools/ui-testing"
$U/check-sign-out.py                            # signed out once, signed out everywhere
$U/check-layout.py                              # no page runs out of its frame
```

## If something goes wrong

| Symptom | Cause and fix |
|---|---|
| `render-realm.py`: *missing or empty in infrastructure/.env* | run `python3 tools/setup/init-env.py` |
| A service stops at start with *Access denied for user* | the MySQL login or password in `.env` is wrong: fix `SCM_LOCAL_DB_USER` / `SCM_LOCAL_DB_PASSWORD` |
| A service stops at start with an SSL or *public key retrieval* error | MySQL is not 8.x or TLS is off: check `@@have_ssl` (step 3.1) |
| *Validate failed: Migrations have failed validation* or *found non-empty schema* | the database holds tables the migrations did not create (for example from `database/*.sql`): drop that one database and start the service again |
| Sign-in shows *Invalid client credentials* or *unauthorized_client* | `.env` changed after the realm was imported: render again (3.4) and import that service's file with **If a resource exists: Overwrite**, or recreate the realm |
| The AI employees show identity check *MISSING_AUDIENCE* | file 17 or 20 was not imported: import it (3.6) |
| `docker compose up` fails | Docker is not running (step 5) |
| `start` waits and ends with a service not UP | read `logs/<service>.log` (`tools/scm-services.sh logs <service>`) |

Each service's own `RUNBOOK.md` (`platform-services/<service>/RUNBOOK.md`) has its own troubleshooting table.
