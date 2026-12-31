# Rollingstone SCM - end-to-end demo (procure to ship)

One case of Cola Zero cans, from the purchase order to the customer's truck, through the six transactional services.
Every step is done by the person whose job it is, in the UI of the service that owns that step.

```
buy                    receive and put away        sell                     pick and stage             ship
purchase-order 7112 -> inbound 7113 -------------> order-management 7114 -> warehouse-outbound 7115 -> shipping 7116
                       |  inventory 7111 (stock)   |  inventory (reserve)   |  inventory (issue)       |  carrier-master 7109
                       +-> purchase-order          +-> warehouse-outbound   +-> shipping               +-> warehouse-outbound
                           (received quantity)         (Kafka)                  (Kafka)                    -> order-management
                                                                                                       audit-service 7102: every step
```

The item is **COLA-ZERO-330-CAN** at **DC-CHI**: SUP-CANCO sells it (CS24, 9.75 USD a case under contract) and nothing
but this demo brings it into DC-CHI, so the cans the customer receives are cans the demo bought. Inventory reserves the
oldest stock first (FIFO): the very first run ships its own lot, later runs ship a lot an earlier run received.

## Three ways to run it

| How | Command | Time |
|---|---|---|
| The API demo (Postman / newman) | `tools/run-demo.sh` | about 15 seconds |
| The API demo and the UI demo, automated | `tools/run-demo.sh --ui` | about 1 minute |
| By hand in the browser | this page, steps 1-7 | 20-30 minutes |

`tools/run-demo.sh` starts any service the flow needs that is not running (through `tools/scm-services.sh`; a service
already running, also from an IDE, is left alone), then runs `postman/end-to-end-demo`. `tools/run-demo.sh --check`
only shows what is up. The same collection opens in Postman: import `postman/end-to-end-demo/` (collection and
environment), fill the twelve `*Secret` values from `infrastructure/.env`, and *Run collection*; the main steps carry a
description of the business step.

Before the first run: MySQL 3306 and Keycloak 8080 up (standalone), every service's Keycloak additions imported, the
dev seeds loaded (they are, on a normal first start).

## By hand

One browser shows one person at a time: Keycloak signs that person in to the next service without asking again, and a
sign-out in one service ends the sign-in in all of them. To keep several people signed in, use private windows or other browsers. Every demo user's password is `SCM_DEMO_USER_PASSWORD` from `infrastructure/.env`.
Pick a short number for this run, e.g. `0412`, and use it where the steps say `<n>`.

Open **inventory** <http://localhost:7111/ui/availability?facility=DC-CHI&owner=ACME-US&item=COLA-ZERO-330-CAN> as
`acme.associate` and note **onHand** and **allocatable**: the end of the demo comes back to them.

### 1. Buy - purchase-order-service <http://localhost:7112>

| Who | Where | Do | You see |
|---|---|---|---|
| `acme.buyer` | **New order** | Order number `UID-<n>`, type STANDARD, organization `ACME-NA-PROC`, legal entity `ACME-US`, supplier `SUP-CANCO`, site `DET-PLANT`, USD, FOB; line 1: item `COLA-ZERO-330-CAN`, supplier SKU `CC-Z330-24`, quantity `100`, unit `CS24`, facility `DC-CHI`, a delivery date three weeks out. **Create draft** | DRAFT, 9.75 a case from the supplier contract (supplier-service) |
| `acme.buyer` | the order | **Submit for approval** | PENDING_APPROVAL; the buyer has no Approve button (four eyes) |
| `acme.buyer2` | **Awaiting my approval** | **Approve** on `UID-<n>` | APPROVED |
| `acme.buyer` | the order | **Issue to supplier** | ISSUED; **Expected receipts** lists it for DC-CHI |

### 2. Receive - inbound-service <http://localhost:7113>

| Who | Where | Do | You see |
|---|---|---|---|
| `acme.buyer` | **New ASN** | ASN `ASN-UID-<n>`, supplier `SUP-CANCO` / `DET-PLANT`, facility `DC-CHI`, shipment reference `BOL-<n>`, TRUCK, shipped an hour ago, arriving tomorrow; line: PO `UID-<n>` line 1, `100` `CS24`, lot `LD-UI-<n>` (keep the `LD-`: it marks a demo lot). **Announce** | ANNOUNCED |
| `acme.associate` | the ASN | **Plan inbound order** (STANDARD) | an inbound order `IB-...`, 100 CS24 expected, 24 EA a case |
| `acme.associate` | the inbound order | dock `DOCK-01`, **Open receipt** | a receipt `RCV-...`; the ASN is ARRIVED |
| `acme.associate` | the receipt | order line 1, quantity `100`, rejected `0`, location `WH-CHI-RCV-RCV-01`, lot `LD-UI-<n>`. **Add count** | one line, 100 accepted |
| `acme.associate` | the receipt | **Confirm receipt** | CONFIRMED; two commands: inventory gets 2400 EA, the purchase order 100 CS24; both CONFIRMED a moment later (refresh); a putaway task |

Check in **purchase-order** (`UID-<n>`): RECEIVED, 100 received. Check in **inventory**, *Balances & receiving*, item
`COLA-ZERO-330-CAN`, lot `LD-UI-<n>`: 2400 EA at `WH-CHI-RCV-RCV-01`.

### 3. Put away - inbound-service

| Who | Where | Do | You see |
|---|---|---|---|
| `acme.associate` | **Putaway tasks**, the open one of the receipt | to location `WH-CHI-PICK-A-A02-01-A`, quantity empty (= all). **Confirm move** | COMPLETED after a refresh (inventory moved the stock) |
| `acme.supervisor` | the inbound order | **Close** | CLOSED; the ASN is CLOSED |

`WH-CHI-PICK-A-A02-01-A` is a shelf bin that takes mixed items. The carton-flow lanes next to it hold COLA-330-CAN and
take one item only: inventory refuses a move there (`LOCATION_SINGLE_ITEM`) and the task stays open with that reason.

Check in **inventory**, *Availability (ATP)*: allocatable is 2400 more than at the start.

### 4. Sell - order-management-service <http://localhost:7114>

| Who | Where | Do | You see |
|---|---|---|---|
| `acme.agent` | **New order** | Order `UID-<n>`, channel WEB, customer `MW-100045`, `ACME-US`, USD; ship to Midwest Grocers DC, 2400 Channahon Rd, Joliet, US-IL 60436, US; line 1: `COLA-ZERO-330-CAN` `1` `CS24` at `15.60`; line 2: `COLA-ZERO-330-CAN` `6` `EA` at `0.70`. **Save draft** | DRAFT |
| `acme.agent` | the order | **Place order** | ALLOCATED after a refresh: inventory reserved 24 + 6 EA |
| `acme.orders` | the order | **Release to warehouse** | RELEASED; a fulfillment order `UID-<n>-F1` |

### 5. Pick and stage - warehouse-outbound-service <http://localhost:7115>

| Who | Where | Do | You see |
|---|---|---|---|
| `acme.supervisor` | **Waiting for release**, the order of `UID-<n>-F1` | **Release to picking** | RELEASED; a pick run with pick work |
| `acme.associate` | **Open pick work (take one)** | **Take** | ASSIGNED to acme.associate |
| `acme.associate` | the pick work | pick line of order line 1: its open quantity (24) into tote `TA<n>`; pick line of order line 2: 6 into tote `TB<n>` | each pick line PICKED; the lot shown is the demo lot inventory reserved |
| `acme.associate` | the outbound order | **Hand off** `TA<n>`, then `TB<n>` (staging location empty = the strategy's) | PICKED, then STAGED; the page links to its shipment |

### 6. Ship - shipping-service <http://localhost:7116>

| Who | Where | Do | You see |
|---|---|---|---|
| `acme.associate` | **To weigh and book**, the new shipment (or the link on the outbound order) | carrier `SBX`, service `GROUND`. **Use this service** | the services table from carrier-master: GROUND and EXPRESS bookable, 68 kg a package |
| `acme.associate` | the shipment | **Weigh** `TA<n>` at 8.7 KG and `TB<n>` at 2.2 KG | both WEIGHED |
| `acme.associate` | the shipment | **Book and print labels** | BOOKED; `BK-SBX-...`; a stand-in label and an SBX tracking number per package |
| `acme.associate` | the shipment | **Put on the carrier's manifest** | MANIFESTED on `MF-SBX-...` |
| `acme.supervisor` | **Manifests**, the open SBX one | **Close and ship** | CLOSED; the shipment SHIPPED with its ship confirmation |

### 7. Every service agrees

- **warehouse-outbound**: the outbound order is SHIPPED, with the tracking number and 24 + 6 EA shipped.
- **order-management**: `UID-<n>` is SHIPPED; `acme.orders` clicks **Close order**: CLOSED.
- **inventory**, *Availability (ATP)*: onHand and allocatable are 2370 EA more than at the start (2400 in, 30 out).
- **purchase-order**: `UID-<n>` RECEIVED, 100 CS24.
- **audit-service** <http://localhost:7102>: search by resource id (`UID-<n>`, the ASN, the inbound order, the outbound
  order, the shipment): every step, who did it, from which service.

## What to point out in a demo

- **Each service owns its step** and talks to the next through its API (commands with retries) or Kafka (events): no
  shared database.
- **Four eyes** on the purchase order; **roles** decide which buttons a person sees (a viewer sees none).
- **Units**: bought and received in cases, stocked and picked in each (base unit), sold in both.
- **Exactly once**: a form sent twice, or an event delivered twice, is counted once.
- **The audit trail** spans all six services.

## Things to know

- Each run leaves 2370 EA of COLA-ZERO-330-CAN at DC-CHI (100 CS24 is the supplier's minimum order; 30 EA ship).
- Closing the SBX manifest ships every shipment on it, including any other shipment waiting on that manifest.
- Run numbers: the API demo uses `PD-`, `ASN-D`, `IB-D`, `SO-D` plus a run id; the UI demo `UID-<time>`.
- Something stuck: each service's RUNBOOK has a troubleshooting table (`platform-services/<service>/RUNBOOK.md`).
