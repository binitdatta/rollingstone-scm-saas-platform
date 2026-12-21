# inbound-service

Port **7113** · databases **scm_inbound_db** and **scm_asn_db** (one service owns both) · Kafka **scm.inbound.events.v1**
(owner), consumes **scm.platform.events.v1**, publishes audit envelopes to **scm.audit.events.v1** · reads from
**enterprise-service** (7104), **warehouse-config-service** (7107) and **purchase-order-service** (7112) · sends receipts
and putaway moves to **inventory-service** (7111) and **purchase-order-service** (7112) through a command log.

What arrives at a warehouse and where it goes: suppliers' **advance shipping notices** (ASNs) checked against the live
purchase orders, **inbound orders** (what a facility expects, from an ASN or straight from a purchase order),
**receipts** counted at the dock, and **putaway** from the receiving location to storage. Confirming a receipt puts the
stock into inventory and records the receipt on the purchase order. Neither call happens inside the receipt's
transaction: both are written to a command log and sent afterwards, with retries.

## What it does

### Setup: one governed type (`catalog/handlers/`)

**Inbound order types** (STANDARD, ASN_REQUIRED, DIRECT from the platform template): whether an order of this type
may only be built from an ASN (`requires_asn`) and whether accepted stock gets putaway tasks (`putaway_required`;
DIRECT receives straight into its final location). Governed like every setup record: DRAFT, four eyes, ETag, history.
The template is copied into each tenant when it becomes ACTIVE.

### ASNs (`engine/AsnService`, database `scm_asn_db`)

An ASN is checked against the purchase orders before it is stored. Every order must be receivable and from the ASN's
supplier (and site). Every line must ship an open order line, in its unit, to the ASN's facility, and no more than the
delivery's open quantity plus the order's over-receipt tolerance. Packages (pallets, cases, parcels with SSCC) may nest
and must not hold more than the lines ship.

```
ANNOUNCED --arrive--> ARRIVED --first receipt--> RECEIVING --all arrived--> RECEIVED --order closed--> CLOSED
    |  (each change = new revision, If-Match)                         \--order closed short------------> CLOSED
    \--cancel (nothing received, no open inbound order)--> CANCELLED
```

What has arrived against an ASN is kept in `asn_receipt_projection`: receipts add rows and never change one.

### Inbound orders (`engine/InboundOrderService`)

Built from exactly one source: an ASN (its lines, less what was already received against it) or a purchase order's
open deliveries to one facility (refused for an ASN_REQUIRED type). The inventory owner of every line is the order's
legal entity. The over-receipt tolerance and the unit conversion (`base_units_per_uom`, for example 24 EA in a CS24) are
copied from the purchase order line.

```
OPEN --first confirmed receipt--> RECEIVING --every line arrived--> RECEIVED --close--> CLOSED
  \--cancel (nothing received)--> CANCELLED        \--close short (comment; SHORTAGE discrepancies)--> CLOSED
```

### Receipts and the command log (`engine/ReceivingService`, `engine/ReceiptDispatcher`)

| Step | What happens |
|---|---|
| open | one unloading at a dock for an OPEN or RECEIVING order; an ANNOUNCED ASN is checked in (ARRIVED) on the way |
| count a line | item, quantity, rejected quantity, receiving location (must be usable and in the order's facility); refused above expected + tolerance (`OVER_RECEIPT_NOT_ALLOWED`); the same `Idempotency-Key` counts once; a line counted by mistake can be removed while OPEN |
| cancel | OPEN -> CANCELLED; nothing was sent anywhere |
| confirm | ONE transaction: order lines updated (DAMAGE / OVERAGE discrepancies), ASN projection and statuses moved on, putaway tasks made (`WAITING_STOCK`), and per line two **commands** written as PENDING |
| send | right after confirm, then a background job every 5 s: PENDING / CONFIRMED / FAILED shown per line and target |
| resend | a supervisor sends FAILED commands again after fixing the cause (a blocked location, an order on hold) |

The two commands per line:
- **INVENTORY_RECEIPT** -> inventory-service `POST /api/v1/receipts`: the accepted quantity, in the item's base unit (EA),
  at the receiving location. On success the line's putaway task learns the inventory balance to move and becomes OPEN.
- **PO_RECEIPT** -> purchase-order-service `POST /api/v1/purchase-orders/{n}/receipts`: everything that arrived, in the
  order's unit, with the rejected part as damaged.

Each command is read in a short transaction, sent over HTTP with no transaction open, and its outcome stored in
another short transaction under a row lock. The command id is the target's `Idempotency-Key`, so a resend after a lost
answer is counted once. A 5xx or timeout is retried with doubling back-off (10 s first, at most 10 min, 8 attempts). A
4xx refusal, or too many attempts, makes the command FAILED. `409 REQUEST_IN_PROGRESS` from the target counts as "retry
later". A late success still confirms a FAILED command.

### Putaway (`engine/PutawayService`)

A task moves a receipt line's accepted stock from the receiving location to storage. Scanning at the destination moves
any part of what is still open. Each scan is sent to inventory-service `POST /api/v1/movements` (`confirm=true`) through
the same command log. Refused while inventory has not confirmed the receipt (`PUTAWAY_WAITING_FOR_STOCK`), for more
than is open, or to the location the stock is already in. A partly put-away task stays IN_PROGRESS.

### Discrepancies

DAMAGE (rejected at the dock), OVERAGE (above expected, within tolerance) and SHORTAGE (closed short). A supervisor
sets them INVESTIGATING, RESOLVED or WAIVED (the last two need a note and close the discrepancy).

### Read models (`engine/InboundQueries`)

Lists and details of ASNs, inbound orders, receipts (with their commands), putaway tasks, discrepancies, the FAILED
commands and moves a supervisor must look at, and the dashboard counts.

Every change writes its status history, `business_audit` and an outbox event in the same transaction.

## Two databases, one service

- One datasource and one transaction: the ASN entities name `scm_asn_db` as their catalog, so a receipt that moves an
  ASN on is still one commit. **Both databases must therefore stay on the same MySQL server.**
- Each database keeps its own Flyway history. `config/InfrastructureConfig` migrates `scm_asn_db` first
  (`classpath:db/asn`), then `scm_inbound_db` (`classpath:db/migration`, plus `db/seed-dev` locally).
- The tenant registry is mirrored into `scm_asn_db` by the tenant sync (`tenant/AsnTenantMirror`).

## Trusted service path

Receipts and moves in inventory- and purchase-order-service normally need a tenant user. Both services accept one more
caller: a client with realm role **scm-integration** (here `scm-inbound-service`). It names the tenant in `X-Tenant-Id`
and the person in `X-On-Behalf-Of`. It may run only these operations, and everything else is refused with
`403 INTEGRATION_NOT_ALLOWED`:

| Target | Allowed operations |
|---|---|
| inventory-service | `receive`, `move`, `move-confirm:*`, `move-unit:*` (permission HANDLE_STOCK) |
| purchase-order-service | `po.receipt` (permission RECEIVE) |

Their audit shows `inbound-service on behalf of <user>`. The allowlists are in each service's `tenant/TenantContext`.

## Roles

Every inbound permission also needs a `tenant_id` claim: ASNs, orders and receipts live in a tenant. Platform users
read them only.

| Permission | What | Roles (plus `tenant-admin`) |
|---|---|---|
| SETUP_EDIT | inbound order types: create, edit, deactivate | warehouse-manager, mdm-data-steward |
| SETUP_APPROVE | approve / reject / reactivate them (not your own edit) | warehouse-manager, mdm-approver |
| ASN | key, change and cancel ASNs | procurement-buyer, procurement-manager, warehouse-supervisor, warehouse-manager |
| RECEIVE | check ASNs in, create inbound orders, open receipts, count, confirm | warehouse-associate, warehouse-supervisor, warehouse-manager, inventory-controller |
| PUTAWAY | confirm putaway tasks | warehouse-associate, warehouse-supervisor, warehouse-manager |
| SUPERVISE | close / cancel inbound orders, resend failed commands, resolve discrepancies | warehouse-supervisor, warehouse-manager, inventory-controller |

## POC shortcuts (documented on purpose)

- **Receiving and putaway only.** The schema also has tables for quality inspection and quarantine, cross-dock, dock
  appointments, labels, documents, reconciliation, serial numbers, weights and unloading work. They exist for later
  and are not used.
- **ASNs are keyed by people** (buyers or the dock) through the API or UI. There is no EDI 856 intake yet.
- **Pallet-rack locations hold one lot**: putaway of a second lot to the same rack slot is refused by inventory. The
  tests put away to carton-flow lanes.
- **Same MySQL server for both databases** (see above). Splitting them would need two transactions and an outbox
  between them.

## Code map

```
catalog/      MasterType (INBOUND_ORDER_TYPE), FieldSpec, Requests, TypeHandler, handlers/InboundOrderTypeHandler
change/       MasterDataService (setup life cycle), ChangeRecorder (business_audit + outbox)
engine/       CommandRunner (tenant, permission, idempotency), InboundJournal (lock, history, events), AsnService,
              InboundOrderService, ReceivingService, ReceiptDispatcher (command log), PutawayService, PoSnapshot
              (purchase order as read), InboundQueries, InboundRequests, Numbers
asn/          ASN header, orders, lines, packages and contents, cancellations, status history, receipt projection
              (JPA, catalog scm_asn_db)
receiving/    inbound orders and lines, receipts, lines, packages, commands, discrepancies, putaway plans, work and
              confirmations, status history (JPA)
idempotency/  IdempotencyService (one result per key and request hash)
remote/       RemoteServices (client credentials: facilities, warehouse locations, purchase orders; deliver() for the
              command log, with X-On-Behalf-Of)
tenant/       TenantContext, TenantSyncListener, AsnTenantMirror, TemplateProvisioner, TemplateReconciler
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          InboundController, MasterDataController (setup), FunctionsController, PlatformController
ui/           InboundUiController (setup, approvals, tenants), ReceivingUiController (ASNs to putaway)
db/asn        V1 schema (= database/scm_asn_db.sql), V2 append-only triggers (status history, receipt projection)
db/migration  V1 schema (= database/scm_inbound_db.sql), V2 template order types, V3 append-only receipt history,
              V4 stock units (base_units_per_uom, putaway uom_code)
db/seed-dev   ACME and GLOBEX registered (in both databases) with the template order types
```
