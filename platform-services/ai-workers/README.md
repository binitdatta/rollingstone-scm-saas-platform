# ai-workers

Port **7122**. Phase 3: AI employees that find their own work. One service for all of them, one database per worker.

| Worker | Code | Work | Database | Signs in as |
|---|---|---|---|---|
| **Kai**, inventory controller | `inventory-controller` | stock differences | `scm_ai_inventory_db` | `scm-ai-workers-<tenant>` |
| **Riley**, buyer | `buyer` | shortages | `scm_ai_procurement_db` | `scm-ai-workers-procurement-<tenant>` |
| **Morgan**, order desk | `order-desk` | customer orders that wait for stock | `scm_ai_fulfillment_db` | `scm-ai-workers-fulfillment-<tenant>` |
| **Quinn**, wave planner | `wave-planner` | orders that wait to be picked | `scm_ai_wave_db` | `scm-ai-workers-wave-<tenant>` |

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

## What Riley does

A buyer enters a reorder point and a target level per item and warehouse. Riley watches them and advises an order.

1. **Set.** The buyer enters the level under **Reorder levels**. It is accepted only when a supplier can deliver that item there.
2. **Found.** A plain rule compares the reorder point with available stock plus stock on order. This costs nothing.
3. **Judged.** Riley compares the suppliers' price, lead time, minimum and order multiple. Only now Claude is used.
4. **Advised.** One purchase order proposal, or the reason why ordering is wrong, for example a late delivery to chase.
5. **Decided.** A buyer approves in the approval inbox. From 1,000 on, a procurement manager must approve too. This counts the units the order is written in: a pallet of 2,400 cans counts as 1.
6. **Carried out.** The approval creates a draft. People submit, approve and issue it.
7. **Closed.** When the order is issued. When the draft is cancelled, the case goes back to a person.

Orders in preparation count as on order, so nothing is ordered twice. **Reorder levels** shows them separately, because a
forgotten draft can hide a shortage. A rejected shortage stays quiet for 7 days, or until the level is saved again.
Riley does not forecast and never changes a level.

## What Morgan does

Placing an order reserves its stock. What cannot be reserved is a backorder. Morgan settles orders with backorders.

1. **Found.** A plain rule reads the open backorders and opens one case per order. This costs nothing.
2. **Judged.** Morgan weighs free stock in every warehouse, the next deliveries, holds and the day the customer wants. Only now Claude is used.
3. **Advised.** One plan: reserve again, ship the missing part from another warehouse, ship the reserved part now, or wait until a day.
4. **Decided.** An order manager approves in the approval inbox.
5. **Carried out.** The approval does that one step in order management. People release the order and people cancel.
6. **Closed.** Stock reserved, part on its way, or day agreed. If no stock was reserved after all, the case goes back to a person.

An order becomes a case again only when something changed: a new backorder, more stock that could cover it, the agreed day has
passed, or 7 days went by. After a rejection more stock alone does not reopen it.

## What Quinn does

Orders that reached the warehouse wait until somebody releases them to picking. Quinn advises which of them go together, as one wave.

1. **Found.** A plain rule reads the waiting orders and opens one case per warehouse. This costs nothing.
2. **Judged.** Quinn weighs priority, ship-by time, customer, size and the pick work the warehouse still has. Only now Claude is used.
3. **Advised.** One wave: these orders now, those later, and why. Or no wave now.
4. **Decided.** A warehouse supervisor or manager approves in the approval inbox.
5. **Carried out.** The approval plans the wave and releases it to picking in warehouse-outbound-service. An order that was held,
   cancelled or released in the meantime is refused with the reason; the others go.
6. **Closed.** The case shows the wave and how many orders went.

A warehouse becomes a case again when a new order arrives or one becomes due within 24 hours; otherwise 4 hours after a wave and
24 hours after a rejection. Orders on hold or already in a wave do not count.

## Who owns what

| | Owner |
|---|---|
| Stock, counts, corrections | inventory-service |
| Suppliers, prices, lead times | supplier-service |
| Purchase orders | purchase-order-service |
| Customer orders, reservations, the day stock is expected | order-management-service |
| Orders at the warehouse, waves, pick work | warehouse-outbound-service |
| Reorder levels | ai-workers (until there is a replenishment service) |
| Cases: found, asked, advised, decided, result | ai-workers |
| The AI employees' thinking and instructions | agent-runtime |
| Their tools | mcp-gateway |
| Decisions of people | approval-inbox |
| Claude calls and budget | llm-gateway |
| Evidence | audit-service and ai-audit |

Each worker's own sign-in may read, and give its AI employee a task. It cannot touch stock or orders, decide, or pause
anyone.

## States of a case

`OPEN` (waits for the AI employee) → `AI_WORKING` → `WAITING_DECISION` → `CARRYING_OUT` → `CLOSED`, and `NEEDS_ATTENTION` when only a
person can go on (ask again, or close with a note).

## When something is missing

| | |
|---|---|
| A service stops | the case waits, says for what, and goes on by itself |
| The AI employee is paused | new cases wait |
| The AI budget is used up | tried again every hour, or on **Look now** |
| The daily task limit is reached | the case waits for room; a governor can raise the limit under **What Kai watches** (or Riley, Morgan, Quinn) |
| A run fails | two more tries, then `NEEDS_ATTENTION` |
| An answer is lost | the same `Idempotency-Key` is sent again, so no second run starts |

## Who may do what

| Role | Worker | Read | Look now, ask again, close | Settings | Reorder levels |
|---|---|---|---|---|---|
| inventory-controller, warehouse-supervisor, warehouse-manager | Kai | yes | yes | no | - |
| procurement-buyer, procurement-manager | Riley | yes | yes | no | enter, change |
| order-manager, customer-service-agent | Morgan | yes | yes | no | - |
| warehouse-supervisor, warehouse-manager | Quinn | yes | yes | no | - |
| ai-agent-operator | all | yes | yes | no | read |
| ai-governance-admin | all | yes | yes | yes | read |
| tenant-admin | all | yes | yes | yes | enter, change |
| auditor, security-admin, platform staff | all | yes | no | no | read |
| tenant-viewer | none: a blind count must stay blind | no | no | no | no |

## Settings per tenant

Automatic check (off at first: with live Claude each case costs money), interval, most tasks in 24 hours (10), smallest
difference or shortage (1 unit; for Quinn: fewest waiting orders), and for Kai, Morgan and Quinn from when on counts and orders are watched.

## REST (`/api/v1`)

| Method | Path | |
|---|---|---|
| GET | `/me`, `/workers`, `/workers/{code}` | who I am; the workers; one worker's overview |
| GET | `/workers/{code}/cases`, `/cases/{id}` | list (`status`, `type`, `q`, `page`, `size`); one case with everything |
| POST | `/workers/{code}/look` | look now |
| PUT | `/workers/{code}/settings` | change what the worker watches |
| POST | `/workers/{code}/cases/{id}/ask-again`, `/close` | when a case needs attention |
| GET, POST | `/workers/buyer/levels` | the reorder levels with stock and orders; enter one |
| GET, PUT | `/workers/buyer/levels/{id}` | one level; change it or switch it off (`version` guards against overwriting) |

Events on Kafka and in audit-service: `AiCaseOpened`, `AiCaseGivenToEmployee`, `AiCaseNeedsAttention`, `AiCaseAskedAgain`,
`AiCaseClosed`, `AiWorkerSettingsChanged`, `ReorderLevelCreated`, `ReorderLevelChanged`. The case id is the correlation id.

## Known limits

- Kai is employed in ACME only. Cases of other tenants wait.
- While a request waits in the approval inbox its case stays open, also when stock arrives meanwhile. The case then says to
  reject the request. Approving it anyway creates a draft nobody needs; the inbox itself does not warn.
- A tenant-viewer can still open Kai's runs in agent-runtime and see the quantities of a blind count there.
- One look of Morgan reads at most 200 short orders and says so when there are more.
- Quinn sees the 60 most urgent orders one by one and is told how many more wait. A wave holds at most 50 orders and 500 lines.
- Quinn does not know how many pickers are at work today, only how much pick work is open.
- With simulated Claude the advice follows a simple rule. The pages say so.
