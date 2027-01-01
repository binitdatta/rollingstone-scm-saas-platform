# shipping-service

Port **7116** · databases **scm_shipping_db** and **scm_transportation_execution_db** · Kafka **scm.shipping.events.v1** (owner), consumes
**scm.warehouse-outbound.events.v1** and **scm.platform.events.v1**, publishes audit envelopes to **scm.audit.events.v1** ·
reads carriers and their services from **carrier-master-service** (7109) with its own client-credentials token.

The parcel dock: every outbound order that **warehouse-outbound-service** (7115) stages becomes a **shipment** with one
**package** per staged tote. The pack bench weighs the packages and chooses a **parcel carrier service** (checked with
carrier-master), **books** it with the built-in carrier simulator (labels with tracking numbers, or a refusal kept as a
**shipping exception**), puts the shipment on the carrier's **manifest** for the facility, and when the carrier collects, a
supervisor **closes the manifest**: every shipment on it is confirmed **SHIPPED**. warehouse-outbound then marks its order
SHIPPED and order management records the fulfillment as shipped.

What is too heavy for a parcel goes by **truck**: weighed shipments are planned on a **load**, which is priced from the carriers'
contracts, offered to a carrier, loaded, followed to the signed delivery, and checked against the carrier's invoice.

## What it does

### Intake (`engine/ShipmentIntake`)

A Kafka listener (group `shipping-outbound-events`) on `scm.warehouse-outbound.events.v1` takes **`OutboundStaged`** for an
ACTIVE tenant: the order (outbound id and number, order and fulfillment numbers, facility, owner, customer, service level,
ship-by), the ship-to address, every line with what was picked (base unit) and every staged container with what it holds
per line. It makes, in one transaction:

- the shipment (`SH-yyMMdd-xxxxxx`, mode PARCEL, destination CUSTOMER, status OPEN) and its order link;
- a line per picked order line (planned = picked; lines with nothing picked are left out);
- the SHIP_TO address (JSON snapshot);
- a package per container (package code = tote barcode, not weighed) with its contents;
- history, and **`ShipmentCreated`** (header + package codes).

Exactly once: `inbox_event` holds the event ids applied, and `shipment_order` is unique per outbound order, so the same
order staged twice gives one shipment. An event without what a shipment needs (no containers, nothing picked, no facility)
is logged and skipped.

### Commands (`engine/ShippingService`)

| Step | Who | What happens |
|---|---|---|
| carrier | SHIP | an OPEN shipment; carrier + service upper-cased and checked with carrier-master first: `UNKNOWN_CARRIER`, `CARRIER_NOT_ACTIVE`, `SERVICE_NOT_OFFERED`, `SERVICE_NOT_ACTIVE`, `MODE_NOT_PARCEL` (422); another tenant's shipment is 404 before any carrier check |
| weigh | SHIP | a package of an OPEN shipment; weight 0.001-1000, KG or LB (`VALIDATION_FAILED` otherwise); again until booked; WEIGHED |
| book | SHIP | an OPEN shipment with a carrier (`NO_CARRIER`), a ship-to (`NO_SHIP_TO`), packages (`NO_PACKAGES`) all weighed (`PACKAGE_NOT_WEIGHED`). The simulator re-checks carrier-master and each package against the service's weight limit (LB × 0.45359237). **Booked**: reference `BK-<carrier>-…`, a label per package with a tracking number, packages LABELED, open exceptions resolved, BOOKED. **Refused**: a REFUSED booking and a shipping exception are committed, then `422 CARRIER_REFUSED "<detail> [<reason>]"` (e.g. `OVER_WEIGHT_LIMIT`) |
| void-booking | SUPERVISE | a BOOKED shipment (not once manifested); booking VOIDED, labels VOID, packages WEIGHED, OPEN again; booking again prints label version 2 |
| manifest | SHIP | a BOOKED shipment goes on the OPEN manifest of its carrier at its facility (opened when there is none: `MF-<carrier>-…`, `CarrierManifestOpened`); MANIFESTED |
| close manifest | SUPERVISE | an OPEN manifest with packages (`MANIFEST_EMPTY`); CLOSED, and for every shipment on it: a ship confirmation (COMMITTED), lines shipped = planned, packages SHIPPED, SHIPPED with shipped_at, **`ShipmentShipped`** |
| resolve exception | SUPERVISE | an OPEN shipping exception of the shipment; RESOLVED |

Shipment status: OPEN → BOOKED → MANIFESTED → SHIPPED (BOOKED → OPEN on void). One OPEN manifest per carrier per facility
is a database rule (`open_manifest_key`, a generated column unique while OPEN).

### Carrier simulator (`engine/CarrierSimulator`)

Stands in for a carrier's booking API. It answers at once: booked, or refused with a reason. Tracking number = carrier
code + package id (9 digits) + label version + a Luhn check digit (package 42, label 1: `SBX00000004218`). The label is a text block (carrier,
service, tracking number, ship-to, from facility, package n of m, weight) ending
`STAND-IN LABEL - CARRIER SIMULATOR - NOT FOR CARRIER USE`; no PDF, no ZPL.

### Events (`scm.shipping.events.v1`)

`ShipmentCreated`, `ShipmentCarrierChosen`, `ShipmentPackageWeighed`, `ShipmentBookingRefused`, `ShipmentBooked`
(packages with tracking numbers), `ShipmentBookingVoided`, `ShipmentManifested`, `ShipmentShipped`, `ShippingExceptionResolved`
on the Shipment; `CarrierManifestOpened`, `CarrierManifestClosed` on the CarrierManifest. Every shipment event carries the
header: shipment number, status, facility, carrier, service, outbound id and number, order and fulfillment numbers.
`ShipmentShipped` adds manifest number, confirmation id, shipped at, booking reference, first tracking number, packages
(code, tracking number, weight) and lines (outbound line id, line number, item, quantity, unit).

warehouse-outbound-service follows Created, Booked, Voided, Manifested and Shipped (its `engine/ShipmentFeedback`); on
`ShipmentShipped` it ships the order and sends order management its `OutboundShipped`.

## Truck loads (`transport/`, database `scm_transportation_execution_db`)

```
PLANNED -> TENDERED -> BOOKED -> LOADING -> IN_TRANSIT -> DELIVERED -> CLOSED
   ^______ declined, withdrawn          CANCELLED: until it leaves
```

| Step | Who | What happens |
|---|---|---|
| plan | PLAN_TRANSPORT | OPEN shipments with every package weighed (`PACKAGE_NOT_WEIGHED`), one facility (`DIFFERENT_FACILITIES`), one delivery area = transport zone of carrier-master (`DIFFERENT_DESTINATIONS`, `NO_TRANSPORT_ZONE`); one stop per address. The shipments get mode FREIGHT: every parcel step refuses them (`ON_A_LOAD`). Needs an `Idempotency-Key` |
| quotes | everyone | carrier-master prices every freight service of the lane for weight, pallets, pick-up day and diesel price, starting at `FACILITY:<code>`; no PARCEL or COURIER; those that cannot, with reasons |
| tender | PLAN_TRANSPORT | the price is asked again and kept with the offer; nobody can send one (`CARRIER_NOT_ELIGIBLE`, `CARRIER_NOT_OFFERED`, `LOAD_CHANGED`). One open offer per load |
| answer, withdraw | PLAN_TRANSPORT | accepted with the carrier's reference (`CARRIER_REFERENCE_REQUIRED`): load and shipments BOOKED, **`ShipmentBooked`** with the reference as tracking number. Declined with a reason, or withdrawn: PLANNED again. An overdue answer is shown, not acted on |
| leave behind, cancel | PLAN_TRANSPORT | before the truck leaves: the shipments are OPEN parcels again, **`ShipmentBookingVoided`** when they were booked; not the last one (`LAST_SHIPMENT`) |
| load | SHIP | a scan per package (`NOT_ON_THIS_LOAD`, `ALREADY_LOADED`) |
| depart | SUPERVISE | trailer and seal; every package is on it (`PACKAGES_NOT_LOADED`): **`ShipmentShipped`** with `loadNumber` instead of a manifest |
| tracking | FOLLOW_TRANSPORT | PROGRESS, or DELAYED with the new day |
| delivery of a stop | FOLLOW_TRANSPORT | who signed, and per shipment received, damaged, refused (`SHIPMENT_NOT_COUNTED`, `COUNT_DOES_NOT_FIT`); the rest is missing. Each of the three opens a delivery problem. **`ShipmentDelivered`**: order management shows it and counts the days for returns from it |
| settle | FOLLOW_TRANSPORT | a word on how the problem was settled |
| invoice | ENTER_FREIGHT_INVOICE | after delivery, in the agreed currency, every number once per carrier (`INVOICE_USED`). At most the agreed price + `SCM_FREIGHT_INVOICE_TOLERANCE_PERCENT` (2) and no open problem: approved at once. Otherwise TO_DECIDE |
| approve, dispute | DECIDE_FREIGHT_INVOICE | never by who entered it or made the deal (`FOUR_EYES`); after a dispute the carrier sends a corrected invoice with a new number |

CLOSED by itself when it is delivered, no problem is open and an invoice is approved. Status history, tracking, proofs and
counts are append-only. Load events (`TransportLoadPlanned` ... `TransportLoadClosed`, `FreightInvoice...`) go to the same topic.
Locks: load, then shipments by id, then packages.

Carrier-master or enterprise down: no load is planned and no price is guessed (503); a booked load can still be loaded, leave and be delivered.

## Roles

| Permission | What | Roles (plus `tenant-admin`) |
|---|---|---|
| SHIP | choose the carrier service, weigh, book, put on the manifest | warehouse-associate, warehouse-supervisor, warehouse-manager |
| SUPERVISE | void a booking, close a manifest, resolve shipping exceptions, let a truck leave | warehouse-supervisor, warehouse-manager |
| PLAN_TRANSPORT | plan loads, offer them, record the answer, cancel | transport-planner, warehouse-manager |
| FOLLOW_TRANSPORT | progress, deliveries, delivery problems | transport-planner, warehouse-supervisor, warehouse-manager |
| ENTER_FREIGHT_INVOICE | enter a carrier's invoice | transport-planner, warehouse-manager, finance-analyst |
| DECIDE_FREIGHT_INVOICE | approve or dispute it | finance-analyst |

Everyone of the tenant reads. Writes need one of the writer roles at the URL level first (a viewer or an order manager gets
`403 ACCESS_DENIED`). Platform staff read any tenant with `X-Tenant-Id` (without it they see the platform's own scope,
which holds no shipments) and cannot ship (`422 NO_SHIPMENTS_IN_TEMPLATE`). A tenant not registered here gets
`403 TENANT_NOT_PROVISIONED`.

## API (`/api/v1`, bearer token with audience `scm-shipping-service`)

| Method | Path | |
|---|---|---|
| GET | `/dashboard` | shipments by status, open / closed manifests, open exceptions |
| GET | `/shipments?status=&mode=&facility=&carrier=&q=` | newest first |
| GET | `/shipments/{number}` · `/shipments/by-outbound/{outboundNumber}` | the shipment with ship-to, lines, packages (weight, contents, labels, tracking, manifest), bookings, confirmation, exceptions, history; ETag |
| PUT | `/shipments/{number}/carrier` | `{"carrierCode","serviceCode"}` |
| POST | `/shipments/{number}/packages/{packageCode}/weight` | `{"weight","weightUom"}` |
| POST | `/shipments/{number}/book` · `/void-booking` · `/manifest` | void takes `{"comment"}` |
| POST | `/shipments/{number}/exceptions/{id}/resolve` | `{"comment"}` |
| GET | `/manifests?status=&carrier=&q=` · `/manifests/{number}` | the manifest with its shipments, packages, tracking numbers, total kg |
| POST | `/manifests/{number}/close` | `{"comment"}` |
| GET | `/shipping-exceptions` | open exceptions, newest first |
| GET | `/carriers/{code}/services` | carrier-master's services of a carrier, with `bookable` |
| GET | `/transport/dashboard` · `/transport/waiting?facility=` | load counts; shipments that can be planned |
| GET | `/loads?status=&carrier=&q=&work=LATE,PROBLEMS,INVOICE` · `/loads/{number}` · `/loads/{number}/quotes?fuelIndex=` | loads; one with stops, offers, tracking, problems, invoices, history; prices |
| POST | `/loads` | `{"shipmentNumbers":[],"pickupDate","pallets"}` |
| PUT | `/loads/{number}/pickup` | another day or number of pallets while PLANNED |
| POST | `/loads/{number}/tenders` · `/tenders/{n}/answer` · `/tenders/{n}/withdraw` | `{"carrierCode","serviceCode","fuelIndex","answerWithinHours"}`; `{"accepted","carrierReference","reason"}` |
| POST | `/loads/{number}/packages` · `/depart` · `/tracking` · `/stops/{n}/delivery` · `/problems/{id}/settle` | the way of the truck |
| POST | `/loads/{number}/shipments/{shipment}/remove` · `/cancel` | `{"comment"}` |
| POST | `/loads/{number}/invoices` · `/invoices/{no}/approve` · `/invoices/{no}/dispute` | `{"invoiceNumber","amount","currencyCode"}`; `{"comment"}` |
| GET | `/me` · `/tenants` | caller capabilities; tenants (platform staff) |

Errors are RFC 9457 problem+json with an `errorCode`. OpenAPI: `/swagger-ui.html`.

## POC shortcuts (documented on purpose)

- **What carriers say about trucks is typed in by people**: answers, progress, the signed delivery. No EDI, no telematics. Parcels have no
  delivery report at all. Loads are put together by people: no route optimisation. Refused, damaged and missing goods are settled in words;
  the goods themselves come back through a return in order management. A shipment taken off a booked load does not change the agreed price.
- **Unused tables.** `scm_shipping_db` also has tables for truck loads and stops (`shipping_load`, `load_stop`,
  `load_shipment`, `load_package`, `loading_task`, `loading_confirmation`, `load_verification`, `load_departure`), trailer
  seals (`trailer_seal`), documents (`shipping_document`), ASNs to the customer (`shipment_asn`), reversals and
  reconciliation (`ship_reversal`, `ship_reconciliation`), dock staging (`staging_assignment`, `active_package_claim`) and
  an inventory command log (`ship_inventory_command`). They are not used: truck loads live in
  `scm_transportation_execution_db`, whose tables for them are complete (agreed price, offers, proofs, invoices).
- **The carrier is simulated**: no carrier API, no rates, no PDF or ZPL label; tracking numbers are made up and marked so.
- **Stock leaves inventory at pick** (warehouse-outbound issues it); shipping makes no inventory call.
- **One package per tote**: no repacking or cartonization; the weight is typed in.
- **Closing a manifest cannot be undone** (no ship reversal).

## Code map

```
engine/       CommandRunner (tenant, permission, idempotency), ShipmentIntake (Kafka), ShippingService (commands),
              CarrierSimulator, ShippingQueries, ShippingJournal (history + events), ShippingRequests, BodyCheck, Numbers
shipment/     shipments, orders, lines, addresses, packages and contents, bookings, labels, manifests and their
              packages, ship confirmations, status history, shipping exceptions (JPA, generated)
transport/    truck loads: LoadService (commands), LoadRules (arithmetic), LoadQueries, LoadRequests, entities (generated by gen-transportation.py)
remote/       RemoteServices (client credentials: carrier profile, transport zones and contract prices from carrier-master)
tenant/       TenantContext (read / operate), TenantSyncListener, TenantRegistry, InboxEvent
change/       ChangeRecorder (business_audit + outbox), BusinessAudit
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          ShippingController, TransportController, PlatformController (me, tenants)
ui/           HomeUiController (overview, scope, tenants, me, guide), ShippingUiController (shipments, manifests, exceptions),
              TransportUiController (loads)
db/migration  V1 schema (= database/scm_shipping_db.sql), V2 platform tenant, V3 append-only history and confirmations
db/transport  V1 schema (= database/scm_transportation_execution_db.sql), V2 append-only history
db/seed-dev   R__dev_tenants (ACME, GLOBEX) - local profile only
```

Generated by `tools/codegen/gen-shipping-*.py` (see `tools/codegen/README.md`). Runbook: `RUNBOOK.md`.
