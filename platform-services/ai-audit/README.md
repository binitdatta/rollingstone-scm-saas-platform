# ai-audit

Port **7121**, database **scm_ai_audit_db**. Phase 2: the AI workforce's evidence.

One task given to an AI employee touches four services: **agent-runtime** thinks, **llm-gateway** calls Claude,
**mcp-gateway** calls the SCM tools (and takes proposals), and the **approval-inbox** lets a person approve before
anything changes. Each one publishes audit events on `scm.audit.events.v1` with the run id in the `ai` block. ai-audit
reads those events, puts each run back together, and keeps every fact **exactly as it was received**, in a per-tenant
**hash chain** that can be verified at any time and is **anchored** daily in audit-service.

It answers: what did the AI employee do for this task, which Claude calls did it make and what did they cost, which
tools did it use and which was it refused, who approved what it proposed and was it carried out, and has anyone
changed any of that since.

ai-audit never calls the four services and they don't call it: it only reads the topic (its own consumer group,
`ai-audit-evidence`, beside audit-service's) and publishes its own events (verifications, anchors) on the same topic.
audit-service 7102 is unchanged.

## What it does

### Intake (`evidence.ingest`, `background.EvidenceIntake`)

For each message of `scm.audit.events.v1`:

1. Kept only if it comes from one of the four AI services, has an `ai` block, a tenant and a run id
   (`ai.executionId`, or `metadata.agentRunId` / `metadata.runId` for llm-gateway's older events). Everything else is
   passed over and counted.
2. The tenant must be registered (tenant sync from `scm.platform.events.v1`). If not yet, the event is **tried again**
   every 5 s for up to 10 minutes (on a first start the tenant sync may simply be behind). After that it is passed over
   as *rejected*, with a warning, so one bad event cannot hold up the topic.
3. In one transaction, under a lock of the tenant's chain:
   - a repeated event id is recognised and kept once;
   - the run's **trace** (`execution_trace`) is found or opened, and its **span** in the service (`trace_span`: the run,
     each Claude call, each tool call, each approval) is opened or extended;
   - the envelope, with any field named like a secret masked, is normalised by MySQL (`CAST(... AS JSON)`) and stored in
     `audit_event` with its SHA-256 **content hash**;
   - what it says is filed: `model_event` (model, tokens, cost, stop reason, prompt and answer **hashes**),
     `tool_event` (tool, effect, duration, outcome), `policy_event` (a tool denied by its grant, a Claude call refused
     by its budget), `approval_event` (proposal, decisions), `business_effect` (what was carried out after approval);
   - the event gets the next number in the tenant's chain: `entry = SHA-256(previous entry · content hash · number ·
     event id)` (`chain_entry`), and the chain's head moves (`audit_chain`);
   - the trace's totals (events, Claude and tool calls, refusals, proposals, effects, tokens, cost) and the hourly
     metric move on.

Events may arrive out of order: the trace keeps the earliest start, the latest end and the status of the latest run
event. The first start reads the topic from the beginning, so the AI history the topic still holds becomes evidence.

### Kept as received (`V3__append_only_evidence.sql`)

Triggers refuse every UPDATE and DELETE on the evidence tables (`audit_event`, the five typed tables, `chain_entry`,
`chain_anchor`, `integrity_check`, `integrity_issue`), even for the service's own database account.

### Verify (`integrity.verify`)

Walks the whole chain in batches and recomputes everything. Issues it finds: `GAP` (entries missing), `BROKEN_LINK`
(an entry does not point at the one before), `EVENT_MISSING`, `CONTENT_CHANGED` (the evidence no longer gives its
hash), `ENTRY_CHANGED`, `HEAD_MISMATCH`, `UNCHAINED_EVENT`, `ANCHOR_MISMATCH`, `ANCHOR_SIGNATURE`. The check and its
issues are kept, and `AiEvidenceChainVerified` goes to audit-service (CRITICAL when it failed).

### Anchor (`integrity.anchor`, `integrity.Anchorer`)

Fixes the chain's head (number and hash), signs it with HMAC-SHA256 (`SCM_AI_AUDIT_ANCHOR_KEY`) and sends it to
audit-service as `AiEvidenceChainAnchored`: a second witness that cannot be rewritten from here. Someone who rewrote
this whole database, chain included, would be caught: the anchors no longer match. Once a day per tenant, after
`SCM_AI_AUDIT_ANCHOR_HOUR_UTC` (default 06:00 UTC), the anchorer anchors the head if it moved and then verifies.
People can also verify and anchor on demand.

What is never here: the task's text beyond its title, Claude's prompts, reasoning and answers, the tools' results.
They stay in agent-runtime and llm-gateway; the evidence holds their hashes, ids, statuses and counts.

## Roles

| Role | Reads | Verifies and anchors |
|---|---|---|
| auditor, tenant-admin, ai-governance-admin | own tenant | yes |
| ai-agent-operator | own tenant | no |
| security-admin, platform-admin | any tenant (X-Tenant-Id / the "Look at" choice) | yes |
| platform-support | any tenant | no |
| anyone else (tenant-viewer, ...) | 403 | no |

Nobody can change or delete evidence: there is no such endpoint, and the database refuses it.

## API (`/api/v1`, bearer token with audience `scm-ai-audit`)

| Method | Path | |
|---|---|---|
| GET | `/me` | who you are, whether you may verify |
| GET | `/overview` | totals, latest runs, latest refusals, the chain |
| GET | `/traces?agent=&status=&q=&denied=true&page=&size=` | AI runs (status: a run status or `ACTIVE`) |
| GET | `/traces/{runId}` | one run: spans (timeline), events, Claude calls, tool calls, refusals, approvals, effects |
| GET | `/events?service=&type=&outcome=&run=&page=&size=` | evidence, newest first |
| GET | `/events/{eventId}` | one event as received, its hash recomputed, its place in the chain |
| GET | `/chain` | head, latest checks and anchors |
| POST | `/chain/verify` | verify the whole chain (201, the check) |
| POST | `/chain/anchor` | anchor the head (201; 409 `NOTHING_NEW`) |
| GET | `/checks/{checkId}` | one check with its issues |
| GET | `/sources` | evidence per service |
| GET | `/tenants` | platform people: tenants and the background work |

Errors are RFC 9457 `application/problem+json` with `errorCode`, `correlationId` and `timestamp`.
Health: `/actuator/health` (database and intake), `/actuator/info`.

## UI (same port)

Overview · AI runs (filters) · one run (timeline across the four services, refusals, Claude and tool calls, proposals
and decisions, what changed in the business, all its evidence) · Evidence · one event (as received, hash, chain) ·
Integrity (Verify, Anchor, checks, anchors) · one check · Tenants (platform people) · Me · Intern guide.
Sign-in with Keycloak (`scm-ai-audit-web`, authorization code + PKCE); no inline scripts or styles (CSP).

## POC shortcuts (documented on purpose)

- Only the core of the schema is used now: traces, the typed evidence, the chain, anchors and checks. Retention
  policies, legal holds, exports, disposal and incidents (their tables exist) come later.
- The anchor's outside witness is audit-service. A production system would also write anchors to WORM storage or a
  timestamping authority.
- llm-gateway reports no call duration, so Claude calls are drawn as points on the timeline.
- agent-runtime's audit events do not name the parent run of a colleague's run, so a colleague's run is a trace of its
  own (agent-runtime's own run page shows the link).
- UI sessions are kept in memory: a restart signs everyone out.

## Code map

| File | |
|---|---|
| `main.py` | one process: Starlette (`/actuator`) + Flask (API, UI); start-up runs migrations and starts the workers |
| `evidence.py` | intake: filter, trace and spans, evidence, typed rows, chain entry, totals |
| `integrity.py` | verify, anchor, the daily anchorer |
| `queries.py` | every read of the API and the UI |
| `api.py`, `ui.py` | REST API, server-rendered UI and sign-in |
| `background.py` | the Kafka consumers: evidence intake, tenant sync |
| `outbox.py` | ai-audit's own events and their relay to the audit topic |
| `security.py`, `config.py`, `db.py`, `migrations.py` | tokens and roles, settings, MySQL, Flyway-style migrations |
| `db/migration/` | V1 baseline (from `database/scm_ai_audit_db.sql`), V2 platform tenant, V3 append-only triggers |
