# approval-inbox

The human-in-the-loop step of the AI workforce (Phase 2, port **7118**, database `scm_ai_hitl_db`).

- AI agents never change anything themselves. Through mcp-gateway they only *propose*:
  - a purchase order;
  - an inventory adjustment;
  - an order hold.
- Each proposal arrives here as an **approval request** under the tenant's approval policy.
- People with the right roles approve or reject it, stage by stage.
- When the last stage approves, the inbox carries out **exactly that action** in the domain service, **as the person
  who approved it**.

Python 3.12, Flask (UI and REST), uvicorn, pymysql, confluent-kafka: the same stack and patterns as mcp-gateway.

```
agent ──MCP──▶ mcp-gateway ──ProposalCreated──▶ Kafka ──▶ approval-inbox ◀── people (UI / REST)
                    ▲                                          │ last approval
                    └──── ApprovalRequest* / ApprovalAction* ──┤ token exchange (approver → domain audience)
                          (scm.approval-inbox.events.v1)       ▼
                                                 purchase-order / inventory / order-management
```

## What it does

### Intake (`inbox.apply_gateway_event`)

It consumes `scm.mcp-gateway.events.v1` with the consumer group `approval-inbox-proposals`.

**ProposalCreated** becomes one `approval_request`:
- `request_uuid` is the gateway's `approvalId`, and `proposal_uuid` is the proposal id.
- The agent, its run, the tool call, the summary, the rationale and the payload are kept.
- The action hash is computed again: SHA-256 over the canonical JSON of {commandType, targetService, tenantId, payload},
  byte for byte the gateway's own computation. `test_action_hash_matches_mcp_gateway` pins it.
- The request becomes `INVALID` and can never be approved when either:
  - the hash differs (`ACTION_HASH_MISMATCH`);
  - the intended call is not the one call its command type allows (`UNSUPPORTED_ACTION`).

| Command type | Service | The only call allowed | Size |
|---|---|---|---|
| `purchase-order.create` | purchase-order-service | `POST /api/v1/purchase-orders` | total quantity |
| `inventory.adjustment.create` | inventory-service | `POST /api/v1/adjustments` | \|quantityDelta\| |
| `inventory.variance.decide` | inventory-service | `POST /api/v1/count-variances/{id}/accept` or `/reject` (recount) | \|difference\| when accepting, 0 for a recount |
| `inventory.count.create` | inventory-service | `POST /api/v1/count-plans` | 0 |
| `order.hold.place` | order-management-service | `POST /api/v1/orders/{n}/holds` | 0 |
| `order.backorder.resolve` | order-management-service | `POST /api/v1/orders/{n}/reallocate`, `/release` or `/expected-supply` | base units short |

The request then waits:
- The tenant's matching policy picks its stages: of the ACTIVE policies for the command type, the one with the highest
  `min_magnitude` the size reaches.
- Stage 1 opens.
- It expires at the gateway's `expiresAt`, but no later than the policy's timeout.

Withdrawals and expiry at the gateway close PENDING requests:
- `ProposalWithdrawn` → `CANCELLED`
- `ProposalExpired` → `EXPIRED`

A withdrawal that arrives after people decided is ignored and logged: that is the POC race.

### Policies (`policies.py`)

Each policy covers one command type, from a size on. Its ordered stages each name:
- the roles that may decide it (any one of them);
- a **quorum**: how many different people must approve.

The defaults below are written for every ACTIVE tenant, at start-up and when a tenant becomes ACTIVE:

| Policy | Applies to | Stages |
|---|---|---|
| PO-STANDARD | purchase orders from 0 units | Buyer: procurement-buyer or procurement-manager, 1 |
| PO-LARGE | purchase orders from 1,000 units, counted in the unit of the order line (a pallet counts as 1) | Buyer (1) → Procurement manager: procurement-manager (1) |
| ADJ-STANDARD | adjustments from 0 | inventory-controller, warehouse-manager or warehouse-supervisor (1) |
| ADJ-LARGE | adjustments from 500 | inventory-controller or warehouse-supervisor (1) → warehouse-manager (1) |
| VAR-STANDARD | count differences from 0 | inventory-controller, warehouse-manager or warehouse-supervisor (1) |
| VAR-LARGE | accepting a count difference from 500 | inventory-controller or warehouse-supervisor (1) → warehouse-manager (1) |
| COUNT-STANDARD | stock counts | inventory-controller, warehouse-manager or warehouse-supervisor (1) |
| HOLD-STANDARD | order holds | order-manager or finance-analyst (1) |
| BACKORDER-STANDARD | plans for orders that wait for stock | order-manager (1) |
| WAVE-STANDARD | waves of orders to picking | warehouse-supervisor or warehouse-manager (1) |

Rules for editing (`PUT /policies/{code}` or the policy page):
- An edit writes a **new version** and archives the old one. Open requests keep the version they started with.
- The last stage carries the action out as its approver, so its roles must be ones the target service accepts for the call:
  - purchase order: procurement-buyer, procurement-manager;
  - adjustment, count difference, stock count: warehouse-supervisor, warehouse-manager, inventory-controller;
  - hold: order-manager, finance-analyst.
- Every command type keeps a policy from size 0.
- Two ACTIVE policies of one command type never share a minimum.

### Decisions (`Inbox.decide`)

Who may decide:
- Only the tenant's own people. Platform staff read; they do not decide.
- Only with a role of the **current** stage.
- Only **once per request**, across all stages. So a two-stage policy always needs two people, and an agent's
  requester can't approve alone.

Every decision is bound to the action hash the person was shown: the form and the API send it back
(`ACTION_CHANGED` when it differs).

What is recorded:
- the person;
- the roles they held;
- the decision and its justification (required for a rejection, 10-1000 characters);
- the hash.

How a request moves on:
- One rejection ends the request.
- When a stage has its quorum of approvals, the next stage opens.
- After the last stage, the request is `APPROVED` and a single-use **grant** for the hash is written.

`approval_candidate`, `approval_decision`, `approval_grant`, `grant_consumption` and `approval_history` are
append-only. MySQL triggers refuse UPDATE and DELETE on them, even from the service's own database account.

### Execution (`Inbox._execute`)

Execution runs right after the approval that completed the request:
1. The hash is checked again over the stored payload, and the grant must be unexpired and unused.
2. The approver's own token (their UI session's access token, or the bearer token of their API call) is exchanged at
   Keycloak (standard token exchange; requester `scm-approval-inbox`) for a token whose audience is the target service.
   The new token keeps the person as subject, with their roles and tenant.
3. The one call is made, with:
   - `Idempotency-Key: approval-<grant uuid>`;
   - `X-Source-System: AI-APPROVAL-INBOX`;
   - `X-Correlation-Id`.

The domain service then:
- applies its own permissions to the person;
- records them as the actor;
- runs its own steps. A purchase order starts as **DRAFT** (submit and the PO approvals follow), and an adjustment as a
  **PENDING_APPROVAL request** (an inventory controller or warehouse manager other than the requester approves it in
  inventory). A hold stays until the order desk releases it.

| Result | Request status | Event |
|---|---|---|
| 2xx | `EXECUTED`, grant consumed, `result_ref` (e.g. "purchase order PO-1043 (DRAFT)") | `ApprovalActionExecuted` |
| 4xx/5xx, outage, exchange refused, no token, hash differs | `EXECUTION_FAILED` + `approval_exception` | `ApprovalActionFailed` |

After a failure, the person who completed the last stage (or anyone eligible for it) retries with the same grant and the
same Idempotency-Key. So a call that did reach the service is not done twice.

### Events and audit (`outbox.py`)

Every change writes, in its own transaction:
- `approval_history`;
- `business_audit`;
- one outbox row.

The relay publishes each event to `scm.approval-inbox.events.v1`, keyed `tenant:ApprovalRequest:id`. The topic is
created with 6 partitions when missing. The event types are:
- `ApprovalRequestCreated`
- `ApprovalDecisionRecorded`
- `ApprovalStageCompleted`
- `ApprovalRequestApproved`
- `ApprovalRequestRejected`
- `ApprovalRequestCancelled`
- `ApprovalRequestExpired`
- `ApprovalActionExecuted`
- `ApprovalActionFailed`
- `ApprovalPolicyChanged`

mcp-gateway consumes them, so its proposal follows (APPROVED, REJECTED, EXECUTED, FAILED).

The audit envelope goes to `scm.audit.events.v1`:
- Request events are category **AI**, with the `ai` block (agentId, executionId = agent run, approvalRequired,
  approvalId, approvalStatus).
- Policy changes are category **CONFIGURATION**.

### Tenants (`background.py`)

`scm.platform.events.v1` keeps `tenant_registry` in step with platform-management-service. Locally, the dev seed
registers ACME and GLOBEX.

## Roles

| Who | May |
|---|---|
| procurement-buyer, procurement-manager, inventory-controller, warehouse-manager, warehouse-supervisor, order-manager, finance-analyst | read; decide the stages their role is in |
| tenant-viewer, auditor, ai-agent-operator | read, comment |
| ai-governance-admin, tenant-admin | read, comment, change policies |
| platform-admin | read every tenant (X-Tenant-Id / "Look at"), change policies; never decide |
| platform-support | read every tenant |

## API (`/api/v1`, bearer token with audience `scm-approval-inbox`)

| Method | Path | |
|---|---|---|
| GET | `/me` | who you are, which stages you decide |
| GET | `/requests?status=&commandType=&agent=&mine=true&page=&size=` | requests (mine = my inbox) |
| GET | `/requests/{approvalId}` | one request: payload, hash, stages and decisions, grant, history, comments, exceptions, links |
| GET | `/proposals/{proposalId}` | the request of a gateway proposal |
| POST | `/requests/{id}/approve` | `{"actionHash", "justification"?}`; carries the action out when it completes the request |
| POST | `/requests/{id}/reject` | `{"actionHash", "justification"}` |
| POST | `/requests/{id}/retry` | after `EXECUTION_FAILED` |
| POST | `/requests/{id}/comments` | `{"comment"}` |
| GET | `/policies`, `/policies/{code}` | active policies; one policy with its versions |
| PUT | `/policies/{code}` | `{name, riskTier, minMagnitude, timeoutSeconds, stages:[{name, roles, quorum}], rowVersion?}` |
| GET | `/dashboard`, `/metrics?hours=` | counts, my queue, target health; per policy: requests, approved, rejected, done, failed |

- Errors are RFC 9457 `application/problem+json` with `errorCode` and `correlationId`. Examples: `NOT_AN_APPROVER`,
  `ALREADY_DECIDED`, `ACTION_CHANGED`, `REQUEST_NOT_PENDING`, `REQUEST_EXPIRED`, `NOT_RETRYABLE`, `VALIDATION_FAILED`,
  `NO_BASE_POLICY`, `THRESHOLD_TAKEN`, `STALE_POLICY`.
- Approve and reject answer 200 with the request and an `outcome`. That includes an approval whose execution failed:
  the request is then `EXECUTION_FAILED`, and `outcome.reason` holds the cause.

## POC shortcuts (documented on purpose)

- No delegation, escalation, step-up or notifications yet. The schema has tables for them; they stay empty.
- UI sessions are kept in memory, so a restart signs everyone out. The access token is kept only there, and only
  because approving exchanges it.
- Execution is synchronous in the approver's request, with a 20 s timeout per call. A slow service makes the approval
  slow, never doubled: the Idempotency-Key covers retries.
- The "one decision per person" rule uses the token subject. A person with two Keycloak accounts is two people.
- No idempotency on decisions. A decision is accepted once per person anyway; a repeat answers `ALREADY_DECIDED` or
  `REQUEST_NOT_PENDING`.

## Code map

| File | What |
|---|---|
| `main.py` | process (7118): Flask under uvicorn, `/actuator/health`, start-up (migrations, default policies, Kafka) |
| `inbox.py` | intake, decisions, execution, retry, expiry, policy edits: every write |
| `policies.py` | the three actions, default policies, matching, validation of edits |
| `queries.py` | read models of the API and UI |
| `downstream.py` | token exchange and the call to the domain service |
| `background.py` | tenant sync, proposal intake (Kafka), monitors |
| `api.py`, `ui.py`, `templates/` | REST and the server-rendered UI (OIDC code + PKCE with `scm-approval-inbox-web`) |
| `outbox.py`, `db.py`, `migrations.py`, `security.py`, `config.py` | as in mcp-gateway |
| `db/migration/V1..V3` | schema (from `database/scm_ai_hitl_db.sql`), platform tenant, append-only triggers |
| `tests/` | `test_inbox.py` (ledger, on a throwaway schema), `test_web.py` (API and pages through Flask's test client) |
