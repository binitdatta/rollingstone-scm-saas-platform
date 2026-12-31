# agent-runtime

Phase 2, port **7120**, Python 3.12 + Flask/Starlette + LangGraph. Where the SCM's **AI employees** work.

A person gives an AI employee a task in plain words. The employee works through it step by step:
- it **thinks** with Claude, through llm-gateway (7119);
- it **acts** with MCP tools, through mcp-gateway (7117);
- it **asks a colleague** (another AI employee) when it needs facts outside its own tools;
- it **proposes** changes. A proposal waits for a person in the approval inbox (7118), and the run waits with it.
  When the person decides, the run continues and reports the outcome.

The person watches every step live in the browser.

| Employee | Code | Keycloak client | Tools (MCP endpoint) | May ask | Works for |
|---|---|---|---|---|---|
| Riley, AI Buyer | `buyer` | `scm-agent-acme-buyer` | procurement with `find_supply_options` (+ `propose_purchase_order`), `get_item_availability`, `list_stock_balances` | inventory-controller | procurement-buyer, procurement-manager |
| Morgan, AI Order Desk | `order-desk` | `scm-agent-acme-order-desk` | orders (+ `propose_order_hold`), `get_item_availability` | inventory-controller, buyer | order-manager, customer-service-agent |
| Kai, AI Inventory Controller | `inventory-controller` | `scm-agent-acme-inventory-controller` | inventory (+ `propose_inventory_adjustment`) | buyer | inventory-controller, warehouse-* |
| Quinn, AI Wave Planner | `wave-planner` | `scm-agent-acme-wave-planner` | warehouse (+ `propose_wave`) | nobody | warehouse-supervisor, warehouse-manager |
| GLOBEX AI Buyer | `buyer` | `scm-agent-globex-buyer` | procurement | nobody | procurement-* |

The employees are defined in `catalog.py` and provisioned for every ACTIVE tenant at start-up (and when a tenant becomes
ACTIVE) in `scm_ai_agent_registry_db`. Each one has:
- a definition;
- a version with its instructions;
- its tool grants;
- its limits;
- an approved review;
- a production deployment;
- its identity binding to the Keycloak client.

Two databases:
- `scm_ai_agent_registry_db`: who the employees are. Definitions, versions, identities, grants, limits, reviews,
  deployments, health checks, colleagues (dependencies), metrics.
- `scm_ai_orchestration_db`: what they do. Runs and their scope, budget, queue, leases, attempts, signals and cancels;
  node executions with their model calls and tool calls; approval waits; outcomes; the timeline (`run_event`); and the
  LangGraph checkpoints (`graph_checkpoint`, `graph_blob`, `graph_write`, indexed by `run_checkpoint`).

## How a run works

The loop is a LangGraph `StateGraph` (`graph.py`). It is recorded as the workflow `agent-loop` v1 with four nodes:

```
            +---------+  tool calls   +-------+  a proposal or a colleague   +--------+
  task ---> |  think  | ------------> |  act  | ---------------------------> |  wait  |  (interrupt: the run sleeps)
            +---------+ <------------ +-------+ <--------------------------- +--------+
                 |        results                    the decision / answer
                 | no more tool calls
                 v
            +---------+
            | finish  | ---> final answer
            +---------+
```

- **think** (`runs.RunContext.think`). One Claude call through llm-gateway, made with the official Anthropic SDK:
  - `base_url` = llm-gateway, `api_key` = the employee's own Keycloak token (client credentials);
  - headers `X-Agent-Run-Id`, `X-Agent-Version`, `X-Correlation-Id`;
  - adaptive thinking with summarized display, the version's `effort`, prompt caching;
  - no forced tool choice;
  - the assistant turn goes back to Claude unchanged, thinking blocks included.

  The tools offered are the version's granted tools, as mcp-gateway lists them (name, description, input schema), plus
  `ask_colleague` when a colleague may be asked. llm-gateway decides the model (Opus 5.5 by default), adds server-side
  refusal fallbacks and enforces the budgets.
- **act**. Runs the tool calls one by one:
  - **An MCP tool**: called through mcp-gateway with the employee's token. mcp-gateway checks the grant again. Errors
    (for example `DENIED [NO_GRANT]`) go back to Claude as error results.
  - **A tool the version does not grant**: refused here, without calling mcp-gateway.
  - **`propose_*`**: when mcp-gateway answers `PENDING_APPROVAL`, an `approval_wait` is opened and the graph moves to
    **wait**.
  - **`ask_colleague`**: starts a child run for the colleague (`parent_run_id`, trigger `COLLEAGUE`, higher queue
    priority), then waits. A question chain is at most 2 deep, and nobody is asked twice in a chain.
- **wait**. `langgraph.types.interrupt(...)`: the run's state is checkpointed in MySQL and the worker lets go.
  The run is resumed with `Command(resume=...)` when its signal arrives:
  - **APPROVAL**: from `scm.approval-inbox.events.v1`, when the action was carried out (EXECUTED), REJECTED, CANCELLED
    or EXPIRED. Also from `scm.mcp-gateway.events.v1` (ProposalWithdrawn / ProposalExpired). "Approved" and "carrying
    it out failed" are shown in the timeline, but the run keeps waiting.
  - **COLLEAGUE**: when the child run ends.

  What happened becomes the tool's result, and Claude continues.
- **finish**. The final answer, a short report.

Running runs (`runs.Runtime`):
- **Queue.** `run_queue` is claimed with `FOR UPDATE SKIP LOCKED`, respecting each employee's `max_parallel_runs`. A
  paused employee's queued runs wait.
- **Lease and fence.** Each claim upserts `run_lease` with `fence_token + 1` and records a `run_attempt`. Before every
  node the worker renews the lease with its fence. A worker whose fence is no longer current stops.
- **Sweeper (every 15 s).** It queues again the runs of dead workers; they continue from their last checkpoint. It
  expires approval waits after the proposal's `expiresAt`, and times out runs past their deadline. The deadline moves
  past a wait: the proposal's expiry, or the colleague's deadline.
- **Limits from the version.** `max_steps` (Claude calls), `max_runtime_seconds` and `max_parallel_runs`.
- **Cancel.** Stops a queued or waiting run at once, and a running one after its current step. Its open waits are
  closed and its child runs are cancelled. A proposal it still had in the approval inbox is withdrawn (mcp-gateway follows
  the `AgentRunCancelled` event).
  - The proposal itself stays in the inbox, where the approver can reject it.

Recorded as it happens:
- a node execution per step;
- every Claude call, with llm-gateway's request id, model, stop reason, tokens and latency;
- every tool call, with server, tool, error and proposal id;
- the timeline the person watches: TASK, THINKING (Claude's summarized reasoning), MESSAGE, MODEL_CALL, TOOL_CALL,
  TOOL_RESULT, PROPOSAL, WAITING, DECISION, COLLEAGUE_ASK, COLLEAGUE_ANSWER, FINAL, ERROR/END;
- status history, incidents and hourly metrics;
- outbox events on `scm.agent-runtime.events.v1` and the AI audit trail (`scm.audit.events.v1`, with `ai.agentId` =
  the employee's client and `ai.executionId` = the run).

Prompts and tool results are kept only in the run's own timeline and checkpoints (tenant data, in this database). The
audit trail and the events carry ids, statuses and counts.

## Who may do what

| | Read | Give tasks | Cancel | Pause / resume / new version / identity check |
|---|---|---|---|---|
| ai-agent-operator, ai-governance-admin, tenant-admin | yes | every employee | yes | governance roles only |
| business roles (procurement-buyer, order-manager, ...) | yes | the employees that work for them | their own tasks | no |
| tenant-viewer, auditor, staff | yes | no | no | no |
| platform-admin / platform-support (X-Tenant-Id) | yes | no (employees work for their tenant's people) | admin | platform-admin |
| AI agents (role ai-agent) | refused: they work inside the runtime | | | |

Schedules: everyone who may read sees them; only ai-governance-admin, tenant-admin and platform-admin create, change,
switch on and off, archive and **Run now** (a schedule spends the employee's Claude budget with no person watching).

## Schedules

An employee can start a set task by itself at set times (`agent_schedule`, folder `db/registry`, migration V4). Four
simple choices, each in a time zone: every N minutes (5 to 1440), every hour at minute M, every day at HH:MM, weekdays
(Mon-Fri) at HH:MM. No cron text. Business-event triggers (`agent_trigger`) wait for Phase 3.

- The scheduler is a thread in the runtime (`SCM_AGENT_SCHEDULER_ENABLED`, default true) that looks every 15 seconds.
  When a schedule is due it moves the next due time on and commits **before** it starts the run, so each due time fires
  once, also with several runtimes (`FOR UPDATE SKIP LOCKED`).
- A due time is not run late: more than 10 minutes late (the runtime was down) it is recorded as MISSED. It is skipped
  while the employee is paused (SKIPPED_PAUSED) and while the schedule's previous run is still going, also when it waits
  for an approval (SKIPPED_STILL_RUNNING). Runs never pile up.
- The run is an ordinary run: trigger `SCHEDULE`, started by "Schedule: <name>", with run scope `SCHEDULE=<id>`; it
  proposes and waits for people like any other.
- Every due time, skip and Run now is a row of `agent_schedule_fire` (append-only) and an event
  (AgentScheduleFired / AgentScheduleSkipped); creating, changing, switching and archiving are in `business_audit` and
  the audit trail (AgentScheduleCreated / Changed / Enabled / Disabled / Archived), each with the governor's reason.
- **Run now** starts the task at once, on or off, without moving the next due time: how a governor tries a schedule.
- The schedule follows the employee's active version. Each ACME employee comes with one demo schedule, switched
  **off**: Riley "Morning stock check" (weekdays 08:00), Morgan "Backorder review" (daily 09:00), Kai "Holds review"
  (daily 07:30), Quinn "Waiting orders review" (weekdays 07:00), America/Chicago.

## REST API (`/api/v1`, bearer tokens with audience `scm-agent-runtime`)

| Method | Path | |
|---|---|---|
| GET | `/me` | roles, `mayGiveTasksTo`, `canGovern` |
| GET | `/overview` | employees with 24 h counts, what waits for a person, recent and active runs |
| GET | `/agents`, `/agents/{code}` | employees; detail with versions, reviews, deployments, health checks, scopes, metrics |
| POST | `/agents/{code}/runs` | `{"task": "..."}` gives the employee a task: 202 with `runId` and `Location`. With an `Idempotency-Key`, a repeated request returns the first run (`Idempotent-Replayed: true`) and never starts a second. Services with the role `ai-work-dispatcher` (ai-workers) may give tasks, and nothing else |
| POST | `/agents/{code}/pause`, `/resume` | `{"reason", "rowVersion"?}` |
| PUT | `/agents/{code}` | new version: `{"instructions", "effort", "maxSteps", "maxRuntimeSeconds", "maxParallelRuns", "reason", "rowVersion"}` |
| POST | `/agents/{code}/identity-check` | gets the employee's token from Keycloak and checks audiences, role, tenant |
| GET | `/runs?agent=&status=&initiator=&topLevel=&page=&size=` | `status=ACTIVE` = still going |
| GET | `/runs/{id}` | the run with its timeline, colleague runs, model calls, tool calls, approval waits, history, nodes, checkpoints |
| GET | `/runs/{id}/events?after=n` | status and the timeline after entry n (what the live view polls) |
| POST | `/runs/{id}/cancel` | `{"reason"?}` |
| GET | `/schedules?agent=&archived=true`, `/agents/{code}/schedules` | schedules with when, next run (UTC and local), last outcome and run |
| POST | `/agents/{code}/schedules` | `{"name", "task", "frequency", "intervalMinutes" \| "atMinute" \| "atTime", "timeZone", "enabled", "reason"}`: 201 |
| GET | `/schedules/{id}` | the schedule with its last 25 due times and what happened |
| PUT | `/schedules/{id}` | change any of the fields above: `{..., "reason", "rowVersion"?}` |
| POST | `/schedules/{id}/enable`, `/disable`, `/archive` | `{"reason", "rowVersion"?}` |
| POST | `/schedules/{id}/run-now` | starts its task now: 202 with `runId` and `Location` |
| GET | `/tenants` | platform staff |

Errors are RFC 9457 `application/problem+json` with `errorCode`, `correlationId` and `timestamp`, plus `violations` for
400s.

## UI

Sign-in is Keycloak (authorization code + PKCE, client `scm-agent-runtime-web`). There are no inline scripts: the live
view is `static/js/run-live.js`, which polls `/ui/runs/<id>/live.json` and appends timeline entries that the server
renders with the page's own template.
- **Overview**: the employees, what they are doing, what waits for a person's decision.
- **AI employees**: job, tools, colleagues, identity. Each one has a profile with its instructions and versions, and
  governance forms.
- **Chat**: give one employee a task, with suggested tasks that use the ACME demo data, and see your earlier tasks and
  its answers.
- **Runs**, and the **live view** of one run: Claude's reasoning, each Claude call (linked to its cost in llm-gateway),
  each tool call and result, the proposal with a button to the approval inbox, the decision with a link to what was
  created, the colleague's linked run, and the final answer.
- **Schedules**: every schedule, when it runs next and what it did last; a page per schedule with its history (each
  due time: started, skipped or missed, with the run) and, for governors, switch on/off, change, Run now and archive.
  The employee's page lists its schedules.
- **Intern guide**: what an AI employee is, the three doors, one run step by step, how to try it in the browser.

A yellow banner says when llm-gateway runs **Simulated Claude**. The employees then answer with stand-in text and call
tools only when a task carries a `simulate:tool` line, as the automated tests do. The chat page then offers **Scripted
demos** (ACME data): one-click tasks whose `simulate:tool` line makes the employee call a real tool, propose a purchase
order that waits in the approval inbox, ask a colleague, or try a tool it is not given. Every suggested task has a one-click
Send button as well.

## Configuration (infrastructure/.env)

`SCM_AGENT_RUNTIME_PORT` (7120), `SCM_LLM_GATEWAY_URL` (http://localhost:7119), `SCM_MCP_GATEWAY_URL`
(http://localhost:7117), `SCM_AGENT_EFFORT` (medium), `SCM_AGENT_MAX_TOKENS` (8000), `SCM_AGENT_WORKERS` (4),
`SCM_AGENT_LEASE_SECONDS` (180), `SCM_AGENT_SCHEDULER_ENABLED` (true), `SCM_AGENT_RUNTIME_WEB_CLIENT_SECRET`.

Each employee's client secret is `SCM_AGENT_<TENANT>_<CODE>_SECRET`; mcp-gateway's realm additions created these.

## Developers

- Tests: `uv run pytest`. 25 tests, in-process, against `scm_ai_agent_registry_pytest_db` and
  `scm_ai_orchestration_pytest_db`, with a scripted Claude, scripted MCP tools and a stand-in Keycloak. They cost
  nothing and use no network.
- API tests: `tools/api-testing/run-agent-runtime.sh` (93 requests, about 320 assertions). These run against the real gateways, the approval
  inbox and Kafka, with a SIMULATED llm-gateway (the script checks this).
- UI crawl: `tools/ui-testing/crawl-agent-runtime-ui.py` (`--chat`, `--demos`, `--forms`, `--user acme.viewer`).
- Keycloak: `tools/codegen/gen-agent-runtime-realm-additions.py`, then `infrastructure/keycloak/render-realm.py`.
  Partial import of `generated/rollingstone-scm-agent-runtime-additions.json` with **Overwrite**: it gives the
  existing AI employee clients the second audience, `scm-llm-gateway`.
- Schema: `tools/codegen/gen-agent-runtime-schema-edits.py` (edits to the supplied SQL) and
  `gen-agent-runtime-migrations.py` (V1 to V3 + dev seed).
