# ai-workers

Port **7122**, database **scm_ai_inventory_db**. Phase 3: AI employees that find their own work. One service for all of
them, one database per worker. Today: **Kai**, the inventory controller. Riley and Morgan follow.

## What Kai does

A count finds another quantity than the system holds, or another system reports another quantity. Kai explains the likely
cause and advises. A person decides.

1. **Found.** A plain rule reads inventory-service and opens one case per difference. This costs nothing.
2. **Judged.** The case goes to Kai as a task in agent-runtime. Only now Claude is used.
3. **Advised.** Kai makes one proposal: accept the count, count again, or plan a new count.
4. **Decided.** A person approves or rejects it in the approval inbox. From 500 units on, a warehouse manager must approve too.
5. **Carried out.** An accepted count asks inventory-service for a correction. A second person approves it there. Only then stock changes.
6. **Closed.** The case shows the result and who decided what.

A mismatch with another system leads to a count, never directly to a correction. Items have no unit cost in this system,
so cases are ranked by units, not by money.

## Who owns what

| | Owner |
|---|---|
| Stock, counts, corrections | inventory-service |
| Cases: found, asked, advised, decided, result | ai-workers |
| Kai's thinking and instructions | agent-runtime |
| Kai's tools | mcp-gateway |
| Decisions of people | approval-inbox |
| Claude calls and budget | llm-gateway |
| Evidence | audit-service and ai-audit |

ai-workers signs in as `scm-ai-workers-<tenant>`: it may read, and give an AI employee a task. It cannot touch stock,
decide, or pause anyone.

## States of a case

`OPEN` (waits for Kai) → `AI_WORKING` → `WAITING_DECISION` → `CARRYING_OUT` → `CLOSED`, and `NEEDS_ATTENTION` when only a
person can go on (ask Kai again, or close with a note).

## When something is missing

| | |
|---|---|
| A service stops | the case waits, says for what, and goes on by itself |
| Kai is paused | new cases wait |
| The AI budget is used up | tried again every hour, or on **Look now** |
| The daily task limit is reached | the case waits for room; a governor can raise the limit under **What Kai watches** |
| A run fails | two more tries, then `NEEDS_ATTENTION` |
| An answer is lost | the same `Idempotency-Key` is sent again, so no second run starts |

## Who may do what

| Role | Read | Look now, ask again, close | Settings |
|---|---|---|---|
| inventory-controller, warehouse-supervisor, warehouse-manager, ai-agent-operator | yes | yes | no |
| ai-governance-admin, tenant-admin | yes | yes | yes |
| auditor, security-admin, platform staff | yes | no | no |
| tenant-viewer | no: a blind count must stay blind | no | no |

## Settings per tenant

Automatic check (off at first: with live Claude each case costs money), interval, most tasks in 24 hours (10), smallest
difference (1 unit), and from when on counts are watched.

## REST (`/api/v1`)

| Method | Path | |
|---|---|---|
| GET | `/me`, `/workers`, `/workers/{code}` | who I am; the workers; Kai's overview |
| GET | `/workers/{code}/cases`, `/cases/{id}` | list (`status`, `type`, `q`, `page`, `size`); one case with everything |
| POST | `/workers/{code}/look` | look now |
| PUT | `/workers/{code}/settings` | change what Kai watches |
| POST | `/workers/{code}/cases/{id}/ask-again`, `/close` | when a case needs attention |

Events on Kafka and in audit-service: `AiCaseOpened`, `AiCaseGivenToEmployee`, `AiCaseNeedsAttention`, `AiCaseAskedAgain`,
`AiCaseClosed`, `AiWorkerSettingsChanged`. The case id is the correlation id.

## Known limits

- Kai is employed in ACME only. Cases of other tenants wait.
- A tenant-viewer can still open Kai's runs in agent-runtime and see the quantities of a blind count there.
- With simulated Claude the advice follows a simple rule. The pages say so.
