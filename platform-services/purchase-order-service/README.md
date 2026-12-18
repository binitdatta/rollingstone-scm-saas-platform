# purchase-order-service

Port **7112** · database **scm_purchase_order_db** · Kafka **scm.purchase-order.events.v1** (owner), consumes **scm.platform.events.v1**,
publishes audit envelopes to **scm.audit.events.v1** · calls **reference-data-service** (7103), **enterprise-service** (7104),
**item-service** (7105) and **supplier-service** (7106).

What the tenant buys, from whom, at what price, delivered where and when: **purchase orders** with lines, delivery
schedules, charges and taxes, and their whole life - **submit**, **approval** in amount tiers with four eyes, **issue**
as an immutable revision, supplier **acknowledgments**, **changes** (new revision, approved again), line
**cancellations** decided by a manager, **holds**, **receipts** within tolerances with **discrepancies**, and **close**.
Inbound (receiving) calls the receipt API; until inbound-service exists, a warehouse user or Postman does.

## What it does

### Setup: one governed type (`catalog/handlers/`)

**Purchase order types** (STANDARD, REPLENISHMENT, SPOT, SAMPLE from the platform template): whether orders need
approval, the grand total above which a second stage is needed, and the over / under receipt tolerances (percent),
plus whether more than the over-receipt tolerance is still accepted (as an OVERAGE discrepancy). Governed like every
setup record: DRAFT, four eyes, ETag, history; the template is copied into each tenant when it becomes ACTIVE.

### Orders (`engine/`)

| Step | Who | What is checked |
|---|---|---|
| create / edit (DRAFT) | buyer | every code with its owner; supplier ACTIVE, site its own, item sourced from it under that SKU and purchase unit; price defaults to the contract price for the quantity, payment term to the supplier's term for the legal entity and currency; delivery not before the order date; totals recomputed |
| submit | buyer | supplier may be ordered from today (qualified, contract in force); source still approved; minimum and multiple; no delivery in the past; no active hold |
| approve / reject | stage 1: buyer or manager; stage 2 (grand total above the type's threshold): manager | not the buyer, not the submitter; stage 2 not by the stage 1 approver; reject needs a comment and returns the order to DRAFT |
| issue | buyer | APPROVED, no hold; stores the order as revision N with its SHA-256 (canonical JSON) |
| acknowledge | buyer (for the supplier) | once per supplier reference; quantities within the line; ACCEPTED / PARTIAL set confirmed delivery dates |
| change | buyer | before goods arrive: quantity (one delivery per line), price, discount, dates, new lines → new revision, approval again, issue again |
| cancellation request → approve / reject | buyer asks, manager decides (not the requester) | on orders with the supplier; never more than is open; applied latest deliveries first |
| hold / release | finance, quality, manager | one active hold per type; blocks approve, issue, change, receive |
| receipt / reversal / return | warehouse roles | receipt id + line identify a report (sent twice, counted once); unit of the line; over-receipt tolerance or OVERAGE; damaged → DAMAGE discrepancy |
| cancel | buyer | whole order, before any receipt, comment required |
| close | buyer | RECEIVED, or PARTIALLY_RECEIVED within the under-receipt tolerance (shortage recorded as a waived SHORTAGE) |

Every step writes the status history, `business_audit` and an outbox event in the same transaction.

### Read models (`engine/OrderQueries`)

Order list and detail, issued revisions (with the hash verified), *awaiting my approval* (only what the caller may
decide), *expected receipts* by facility and due date (confirmed or requested; in purchase units and base units),
cancellation requests, discrepancies, and the dashboard.

## Roles

Every order permission also needs a `tenant_id` claim: orders live in a tenant. Platform users read them only.

| Permission | Roles (plus `tenant-admin`) |
|---|---|
| SETUP_EDIT | procurement-manager, mdm-data-steward |
| SETUP_APPROVE | procurement-manager, mdm-approver |
| BUY | procurement-buyer, procurement-manager |
| APPROVE (stage 1) | procurement-buyer, procurement-manager |
| APPROVE_HIGH_VALUE (stage 2) | procurement-manager |
| APPROVE_CANCELLATION | procurement-manager |
| HOLD | procurement-manager, finance-analyst, quality-inspector |
| RECEIVE | warehouse-associate, warehouse-supervisor, warehouse-manager, inventory-controller |

The platform template holds the order types only (platform `mdm-data-steward` / `mdm-approver`, `platform-admin`).

## POC shortcuts (documented on purpose)

- **Receipts by API**: inbound-service does not exist yet; the receipt endpoint stands in for it and does not move stock
  in inventory-service.
- **No requisitions, blanket agreements, documents or exception queues** yet; the tables exist in the schema
  (`database/scm_purchase_order_db.sql`) for later.
- **No re-pricing on change**: a changed quantity keeps the line's price; give a new price in the change if needed.
- **Supplier facts are read live** (cached 60 s) and not stored, except the contract price at order time, kept on the
  line to flag prices above contract.
- **Seeded demo orders** (`PO-DEMO-0001` DRAFT, `PO-DEMO-0002` ISSUED) have no events: they stand for orders that
  existed before the service.

## Code map

```
catalog/      MasterType (PURCHASE_ORDER_TYPE), FieldSpec, Requests, TypeHandler, handlers/PurchaseOrderTypeHandler
change/       MasterDataService (setup life cycle), ChangeRecorder (business_audit + outbox, also for orders)
engine/       CommandRunner (tenant, permission, idempotency), OrderJournal (lock, guard, history, events), OrderBuilder
              (validation, lines, totals), OrderService (life cycle), OrderControlService (cancellations, holds,
              discrepancies), ReceiptService, OrderQueries, OrderViews, OrderRules, OrderRequests, Numbers
order/        orders, addresses, lines, schedules, charges, taxes, approvals, revisions, history, acknowledgments,
              cancellations, receipts, discrepancies, holds (JPA)
idempotency/  IdempotencyService (one result per key and request hash)
remote/       RemoteServices (client-credentials calls to reference-data-, enterprise-, item- and supplier-service,
              fail closed)
tenant/       TenantContext (scope + permission rules), TenantSyncListener, TemplateProvisioner, TemplateReconciler
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          PurchaseOrderController, MasterDataController (setup), FunctionsController, PlatformController
ui/           PurchasingUiController (setup, approvals, tenants), OrderUiController (orders, follow-up pages)
db/migration  V1 schema (= database/scm_purchase_order_db.sql), V2 template order types, V3 append-only triggers
db/seed-dev   ACME and GLOBEX order types, two ACME demo orders
```
