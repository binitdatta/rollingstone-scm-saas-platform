# Rollingstone SCM: demo runbook

A clicks-only script for demonstrating the whole system in a browser: the supply chain first, then the AI employees
that work in it. Every step names the person who does it, the page, what to click and what the audience should see.

| Part | What the audience sees | Time |
|---|---|---|
| 0. Before you start | | 5 min, once |
| 1. Procure to ship | One case of Cola Zero bought, received, sold, picked and shipped by six people in six services | 20-25 min |
| 2. Meet the AI employees | Who Riley, Morgan, Kai and Quinn are, and MCP: the only door through which they reach the business | 5 min |
| 3. An AI employee at work | Riley looks something up, proposes a purchase order, a person approves it, Riley reports the result; Riley asks a colleague | 10-15 min |
| 4. People stay in charge | AI governance pauses an employee; the runtime refuses a tool the employee was not given | 5 min |
| 5. The numbers | Every Claude call, tool call, approval and audit record, with their cost and time | 5-10 min |
| 6. Live Claude reasoning | The same employees deciding by themselves | after the setup in part 6 |
| 7. The AI employees find their own work | Kai, Riley, Morgan and Quinn each find a case, advise, and follow it to its result | 5-10 min each |
| 8. A customer sends goods back | return, arrival, grading, refund | 5 min |

Parts 1 and 3 can be shown on their own. Part 1 is about the business; part 3 is about Agentic AI.

---

## 0. Before you start

**Everything below is done in the browser.** The services must already be running. Starting them is not a browser
step: ask Claude Code to start the demo services and check that they are up. The demo uses:

| Service | Address | Shown in part |
|---|---|---|
| purchase-order | <http://localhost:7112> | 1, 3 |
| inbound | <http://localhost:7113> | 1 |
| inventory | <http://localhost:7111> | 1 |
| order-management | <http://localhost:7114> | 1, 8 |
| warehouse-outbound | <http://localhost:7115> | 1 |
| shipping | <http://localhost:7116> | 1 |
| audit | <http://localhost:7102> | 1, 5 |
| agent-runtime (the AI employees) | <http://localhost:7120> | 2, 3, 4, 5 |
| approval-inbox | <http://localhost:7118> | 3, 5 |
| mcp-gateway (the tools) | <http://localhost:7117> | 2, 5 |
| llm-gateway (Claude) | <http://localhost:7119> | 5 |
| ai-workers (their own work) | <http://localhost:7122> | 7 |

**Signing in.** Every page signs in through Keycloak. All demo people share the demo password.

**Who you are.** The name at the top right is the person you are, the same in every tab. When you change the person in
one tab, the other tabs follow the next time you open a page there.

**Changing the person in a tab.** Click the name at the top right, then **Sign out (ends Keycloak session)**, then
**Sign in**, and enter the next person's user name. Do this whenever a step names a different person from the one at
the top right.

Keep one tab per service. The people:

| User name | Name on screen | Job |
|---|---|---|
| `acme.buyer` | Bianca Okafor | procurement buyer; approves the AI buyer's purchase orders |
| `acme.buyer2` | Daniel Reyes | second buyer: the four-eyes approver |
| `acme.associate` | Arjun Mehta | warehouse associate: receives, puts away, picks, ships |
| `acme.supervisor` | Grace Okafor | warehouse supervisor |
| `acme.agent` | Avery Agent | customer service agent: takes customer orders |
| `acme.orders` | Priya Nair | order manager |
| `acme.quality` | Marco Bianchi | quality inspector: grades what customers send back |
| `acme.ai.operator` | Omar Haddad | AI operator: gives the AI employees their tasks |
| `acme.ai.governor` | Grace Okafor | AI governance: pauses employees, watches cost |
| `acme.auditor` | Priya Nair | auditor: reads the audit trail |

Pick a short number for this demo, for example `0412`. Where a step says `<n>`, type that number.

---

## 1. Procure to ship

**The story.** ACME sells Cola Zero cans (item `COLA-ZERO-330-CAN`) from its Chicago distribution centre `DC-CHI`.
The audience follows one purchase from the supplier to a customer's truck. Each step is done by the person whose job it
is, in the service that owns that step. No service reads another's database: they talk through APIs and events.

**Start: how much stock is there?** In the **inventory** tab, as `acme.associate`, open
<http://localhost:7111/ui/availability?facility=DC-CHI&owner=ACME-US&item=COLA-ZERO-330-CAN>.
Point out **onHand** and **allocatable**. The demo comes back to them at the end.

### 1.1 Buy: purchase-order <http://localhost:7112>

| Who | Click | Fill in / do | The audience sees |
|---|---|---|---|
| `acme.buyer` | **New order** | Order number `UID-<n>`, type STANDARD, organization `ACME-NA-PROC`, legal entity `ACME-US`, supplier `SUP-CANCO`, site `DET-PLANT`, USD, FOB. Line 1: item `COLA-ZERO-330-CAN`, supplier SKU `CC-Z330-24`, quantity `100`, unit `CS24`, facility `DC-CHI`, a delivery date three weeks out. **Create draft** | DRAFT, priced at 9.75 a case from the supplier's contract |
| `acme.buyer` | the order | **Submit for approval** | PENDING_APPROVAL. Bianca has no Approve button on her own order: four eyes |
| `acme.buyer2` | **Awaiting my approval** | **Approve** on `UID-<n>` | APPROVED |
| `acme.buyer` | the order | **Issue to supplier** | ISSUED. **Expected receipts** lists it for DC-CHI |

### 1.2 Receive: inbound <http://localhost:7113>

| Who | Click | Fill in / do | The audience sees |
|---|---|---|---|
| `acme.buyer` | **New ASN** | ASN `ASN-UID-<n>`, supplier `SUP-CANCO` / `DET-PLANT`, facility `DC-CHI`, shipment reference `BOL-<n>`, TRUCK, shipped an hour ago, arriving tomorrow. Line: PO `UID-<n>` line 1, `100` `CS24`, lot `LD-UI-<n>`. **Announce** | ANNOUNCED: the supplier said the truck is coming |
| `acme.associate` | the ASN | **Plan inbound order** (STANDARD) | an inbound order `IB-...`: 100 cases expected, 24 cans a case |
| `acme.associate` | the inbound order | dock `DOCK-01`, **Open receipt** | a receipt `RCV-...`; the ASN shows ARRIVED |
| `acme.associate` | the receipt | order line 1, quantity `100`, rejected `0`, location `WH-CHI-RCV-RCV-01`, lot `LD-UI-<n>`. **Add count** | one line, 100 accepted |
| `acme.associate` | the receipt | **Confirm receipt** | CONFIRMED. Refresh once: inventory got 2400 cans and the purchase order 100 cases, and a putaway task appears |

Show it in **purchase-order**: `UID-<n>` is RECEIVED, 100 received.

### 1.3 Put away: inbound

| Who | Click | Fill in / do | The audience sees |
|---|---|---|---|
| `acme.associate` | **Putaway tasks**, the open task of the receipt | to location `WH-CHI-PICK-A-A02-01-A`, quantity left empty (all). **Confirm move** | COMPLETED after a refresh: inventory moved the stock to the shelf |
| `acme.supervisor` | the inbound order | **Close** | CLOSED; the ASN is CLOSED too |

Show it in **inventory**, *Availability (ATP)*: allocatable is 2400 higher than at the start.

### 1.4 Sell: order-management <http://localhost:7114>

| Who | Click | Fill in / do | The audience sees |
|---|---|---|---|
| `acme.agent` | **New order** | Order `UID-<n>`, channel WEB, customer `MW-100045`, `ACME-US`, USD. Ship to Midwest Grocers DC, 2400 Channahon Rd, Joliet, US-IL 60436, US. Line 1: `COLA-ZERO-330-CAN` `1` `CS24` at `15.60`. Line 2: `COLA-ZERO-330-CAN` `6` `EA` at `0.70`. **Save draft** | DRAFT |
| `acme.agent` | the order | **Place order** | ALLOCATED after a refresh: inventory reserved 24 + 6 cans |
| `acme.orders` | the order | **Release to warehouse** | RELEASED, with a fulfillment order `UID-<n>-F1` |

### 1.5 Pick and stage: warehouse-outbound <http://localhost:7115>

| Who | Click | Fill in / do | The audience sees |
|---|---|---|---|
| `acme.supervisor` | **Waiting for release**, the order of `UID-<n>-F1` | **Release to picking** | RELEASED, with pick work |
| `acme.associate` | **Open pick work (take one)** | **Take** | ASSIGNED to Arjun |
| `acme.associate` | the pick work | pick line of order line 1: its open quantity (24) into tote `TA<n>`; pick line of order line 2: 6 into tote `TB<n>` | each line PICKED, from the lot the demo received |
| `acme.associate` | the outbound order | **Hand off** `TA<n>`, then `TB<n>`, staging location left empty | PICKED, then STAGED, with a link to its shipment |

### 1.6 Ship: shipping <http://localhost:7116>

| Who | Click | Fill in / do | The audience sees |
|---|---|---|---|
| `acme.associate` | **To weigh and book**, the new shipment (or the link on the outbound order) | carrier `SBX`, service `GROUND`. **Use this service** | the carrier's services: GROUND and EXPRESS bookable |
| `acme.associate` | the shipment | **Weigh** `TA<n>` at 8.7 KG and `TB<n>` at 2.2 KG | both WEIGHED |
| `acme.associate` | the shipment | **Book and print labels** | BOOKED, a label and a tracking number per package |
| `acme.associate` | the shipment | **Put on the carrier's manifest** | MANIFESTED |
| `acme.supervisor` | **Manifests**, the open SBX one | **Close and ship** | CLOSED; the shipment is SHIPPED |

### 1.7 Every service agrees

- **warehouse-outbound**: the outbound order is SHIPPED, with its tracking number.
- **order-management**: `UID-<n>` is SHIPPED. As `acme.orders`, click **Close order**: CLOSED.
- **inventory**, *Availability (ATP)*: 2370 more cans than at the start (2400 in, 30 out).
- **audit** <http://localhost:7102>, as `acme.auditor`: in **Resource id** type `UID-<n>`, then **Search**. Every
  step, who did it, from which service.

**Point out:** each service owns its step; four eyes on the purchase order; people see only the buttons of their role;
bought in cases, stocked and picked in cans; one audit trail across all services.

---

## 2. Meet the AI employees

**The story.** ACME also has AI employees. They work in the same systems as the people, with their own identities, and
they can only *propose* changes: a person decides.

In a new tab open **agent-runtime** <http://localhost:7120> and sign in as `acme.ai.operator` (Omar Haddad).

| Click | The audience sees |
|---|---|
| **AI employees** | Riley (AI Buyer), Morgan (AI Order Desk), Kai (AI Inventory Controller), Quinn (AI Wave Planner): job, status, tools, colleagues |
| **Riley** | **What Riley may do**: the tools Riley was given. Tools marked *propose* change nothing by themselves: they create a proposal for a person. Below it, **Instructions**: what Claude is told Riley is |
| the **Identity check** line on the left | HEALTHY: Riley has a login of its own in Keycloak, like a person, with access to the tools and to Claude |

**MCP, the only door to the business.** In a new tab open **mcp-gateway** <http://localhost:7117> (it signs in as
Omar).

| Click | The audience sees |
|---|---|
| **Servers & tools** | The MCP servers: procurement, inventory, orders. Each tool has a name, a description and the input it needs: that is all an AI employee knows about the business |
| **Agents** | Each AI employee and the tools granted to it. The gateway checks the grant on every call, with the employee's own login |

Say it plainly: Riley never talks to a database or a service directly. Every action goes through this gateway, which
knows who is asking, checks the grant and records the call.

---

## 3. An AI employee at work

**About the yellow banner.** While it says **Simulated Claude**, the employees' thinking is a free stand-in. The chat
page then offers **Scripted demos**: each one tells the stand-in which tool to call. Everything else is real: Riley's
identity, the gateways, the business services, the approval inbox. Part 6 replaces the stand-in with real Claude.

### 3.1 Riley looks something up

In the **agent-runtime** tab, as `acme.ai.operator`:

1. **AI employees** → **Give a task** on Riley's card.
2. Under **Scripted demos**, on **Look something up**, click **Run this demo**.
3. The live view opens. Point out each step as it appears: the task, Claude's call, the tool call
   (`get_item_availability`) and its result, the answer. Status **Completed**.

### 3.2 Riley proposes, a person decides

1. Back in Riley's chat (**AI employees** → **Give a task** on Riley's card), on **Propose a purchase order**, click
   **Run this demo**.
2. The live view stops at **Waiting for a person's decision in the approval inbox**: Riley proposed 10 cases of COLA-330-CAN from SUP-CANCO and waits.
   Nothing has been ordered yet.
3. Click **Open it in the approval inbox**. A new tab opens the request.
4. In that tab, check the name at the top right. It must be `acme.buyer` (Bianca Okafor): an AI operator may not
   approve a purchase order. If it is anyone else: **Sign out**, **Sign in** as `acme.buyer`, then go back to the
   agent-runtime tab and click **Open it in the approval inbox** again.
5. Show the request: what would be done, the rationale Riley wrote, the policy and its stage (Buyer).
6. Click **Approve** (the note is optional). The page shows *Approved and carried out as you: purchase order
   PO-... (DRAFT)* and the status EXECUTED.
7. Go back to the **agent-runtime** tab. Within a few seconds the run continues by itself: the decision appears with a
   link to the purchase order, Riley thinks once more and reports. Status **Completed**.
8. Click the purchase order link: it opens in purchase-order-service as a DRAFT, so the buyers' own submit and approval
   steps still apply.

**Point out:** the AI did the legwork; a person made the decision; the run waited without holding anything; the
outcome is linked from both sides.

### 3.3 Riley asks a colleague

1. In Riley's chat, on **Ask a colleague**, click **Run this demo**.
2. The live view shows Riley asking Kai about holds on COLA-330-CAN. Click **Watch the colleague's run**: Kai works in
   a run of its own, with Kai's own tools and login, and answers.
3. Back in Riley's run: Kai's answer arrives and Riley finishes.

---

## 4. People stay in charge

### 4.1 A tool Riley was not given

In Riley's chat, on **Try a tool Riley is not given**, click **Run this demo**. The live view shows the result
*list_sales_orders: not one of this employee's tools*: only Morgan has the order tools. Riley finishes without it.

### 4.2 AI governance pauses an employee

In the **agent-runtime** tab: **Sign out**, **Sign in** as `acme.ai.governor` (Grace Okafor).

1. **AI employees** → **Morgan**. The governance forms are on Morgan's page (Omar did not see them).
2. Type the reason `Weekly review` and click **Pause**. Morgan is PAUSED.
3. Click **Open the chat (view only)**: the chat says Morgan is paused and takes no new tasks, and offers no box to type in.
4. Back on Morgan's page, type the reason `Review done` and click **Resume**. Morgan is ACTIVE.

---

## 5. The numbers

Stay signed in as `acme.ai.governor`. Open each tab; it signs in as Grace.

| Where | Click | The audience sees |
|---|---|---|
| agent-runtime <http://localhost:7120> | **Overview** | each employee's runs in the last 24 hours, what waits for a person, the latest runs |
| agent-runtime | **Runs**, then one run | every step of the run, its Claude calls, tool calls and approval waits |
| llm-gateway <http://localhost:7119> | **Overview** | calls today, the tenant's budget today, the provider and default model |
| llm-gateway | **Model calls**, then one call | which employee and run made it, the model chosen, tokens, time and cost |
| llm-gateway | **Budgets** | daily and monthly budgets per employee and for the tenant: a call that would break one is refused before it costs anything |
| mcp-gateway <http://localhost:7117> | **Tool calls** | every tool call: which employee, which tool, the outcome and the time |
| mcp-gateway | **Proposals** | every proposal and where it stands |
| approval-inbox <http://localhost:7118> | **Overview** | requests by policy over the last 7 days and the latest decisions |

Then the audit trail: in the **audit** tab as `acme.auditor`, open <http://localhost:7102>, choose **Category** `AI`,
type `agent-runtime` in **Source service**, **Search**. Every run queued, started, waiting, resumed and completed,
and every pause and resume, with who did it.

While Claude is simulated, the costs are zero. With live Claude, the same pages show real tokens and dollars.

---

## 6. Live Claude reasoning

With live Claude the employees decide by themselves which tools to use, in what order, and what to propose.

**Turning it on is a one-time setup, not a demo step**, and cannot be done in a browser: llm-gateway needs a Claude
sign-in and a restart in live mode. Ask Claude Code to turn on live Claude; it walks you through it. From then on,
**every task costs money** (a few cents for a short task, more for long ones), within the budgets shown in part 5.

What changes in the demo:
- The yellow banner disappears, and so do the **Scripted demos**.
- In each chat, use **Tasks to try** and click **Send this task**, or type your own task. For example, ask Riley:
  *Check how much COLA-330-CAN is available at DC-CHI and whether a purchase order for it is already open or
  expected. If nothing is available and nothing is coming, propose a purchase order of 240 from supplier SUP-CANCO for
  delivery in 7 days.*
- The live view shows **Claude's reasoning** entries between the tool calls: click one to open it. It is a summary; the
  raw reasoning is never returned.
- Riley may decide not to propose anything when the facts say no. That is the point: show the reasoning that led there.
- Approving in the inbox works exactly as in part 3.2.

---

## 7. The AI employees find their own work

Until now a person gave each task. In **ai-workers** <http://localhost:7122> the four find their own. Plain rules find the
cases at no cost; Claude is asked only to judge one; a person decides; the case is followed to its result.

| Worker | The story | Who decides | Steps |
|---|---|---|---|
| Kai | a count does not match the books | `acme.controller` | section E of the demo steps |
| Riley | a warehouse falls below its reorder level | `acme.buyer` | section F |
| Morgan | a customer order waits for stock that another warehouse has | `acme.orders` | section G |
| Quinn | orders wait at the warehouse to be picked | `acme.supervisor` | section H |

The steps, click by click, are in `demo-runbook-steps.md` and in section 5 of the System Guide.

---

## 8. A customer sends goods back

**The story.** The customer of part 1 returns 5 cans: 2 damaged, 3 not needed any more. In **order-management** <http://localhost:7114>:

| Who | What | What to point out |
|---|---|---|
| `acme.agent` | asks for the return | within the return policy nobody has to be asked; above 500 USD or after the agreed days an order manager decides |
| `acme.associate` | records the arrival | the goods are in stock again, but nobody can sell them yet |
| `acme.quality` | grades them | damaged goods cannot go back on sale; who received goods cannot scrap them |
| `acme.orders` | pays the refund | freight comes back only for what was our fault; who asked for the return cannot pay it |

The steps, click by click, are section I of `demo-runbook-steps.md`. Payments are simulated: no money moves.

---

## 9. Goods with serial numbers

**The story.** A customer orders a power bank. Every unit has its own serial number, and the system knows which one went to whom:

| Where | What happens | What to point out |
|---|---|---|
| Warehouse outbound <http://localhost:7115> | the picker scans the serial number | a wrong unit is refused while the picker still holds it |
| Order management <http://localhost:7114> | the order shows the unit that left | a recall or a complaint can name the customer |
| Order management, **Returns** | another unit comes back than the one sold | it is refused: no refund for goods we did not sell on this order |

The steps, click by click, are section J of `demo-runbook-steps.md`.

---

## 10. An order that goes by truck

**The story.** 240 cans for Columbus are too heavy for the parcel carrier. They go on a truck, and the money is checked to the end. In **shipping** <http://localhost:7116>:

| Who | What | What to point out |
|---|---|---|
| `acme.manager` | plans a load, compares prices, offers it to a carrier | prices come from the contracts, nobody types one; a suspended carrier cannot be chosen |
| `acme.associate`, `acme.supervisor` | load the truck and let it leave | the truck cannot leave while a package is still on the dock |
| `acme.supervisor` | records the signed delivery | one package is damaged: somebody has to say how that was settled |
| `acme.admin`, `acme.finance` | enter and decide the carrier's invoice | 120 instead of 95 USD: it waits; who entered it cannot approve it |
| `acme.agent`, in order management <http://localhost:7114> | opens the order | the order says who signed, when, and what was damaged |

What the carrier answers and reports is typed in by people: there is no data link to carriers yet.

The steps, click by click, are section K of `demo-runbook-steps.md`.

---

## If something looks wrong

| You see | Do this |
|---|---|
| A sign-in page asking for a different person than the step names | **Sign out**, then **Sign in** as the person the step names |
| You signed in to the approval inbox and landed on the list, not the request | go back to the agent-runtime run and click **Open it in the approval inbox** again |
| The approval inbox shows an old request with a red *Approved, but the service did not do it* | a leftover from testing: ignore it, it expires by itself. Use the button in the run, which always opens the right request |
| A step stays on the previous status | refresh the page once: the next service updates a moment later |
| Morgan says it is paused | as `acme.ai.governor`, on Morgan's page type a reason and click **Resume** |
| A page does not open at all | a service is not running: ask Claude Code to check the demo services |

Each run of part 1 leaves 2370 cans of COLA-ZERO-330-CAN at DC-CHI, and each run of part 3.2 a DRAFT purchase order.
That is expected: the demo can be run again and again.
