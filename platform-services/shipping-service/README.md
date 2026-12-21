# shipping-service

Port **7116** · database **scm_shipping_db** · Kafka **scm.shipping.events.v1** (owner), consumes
**scm.warehouse-outbound.events.v1** and **scm.platform.events.v1**, publishes audit envelopes to **scm.audit.events.v1** ·
reads carriers and their services from **carrier-master-service** (7109) with its own client-credentials token.

The parcel dock: every outbound order that **warehouse-outbound-service** (7115) stages becomes a **shipment** with one
**package** per staged tote. The pack bench weighs the packages and chooses a **parcel carrier service** (checked with
carrier-master), **books** it with the built-in carrier simulator (labels with tracking numbers, or a refusal kept as a
**shipping exception**), puts the shipment on the carrier's **manifest** for the facility, and when the carrier collects, a
supervisor **closes the manifest**: every shipment on it is confirmed **SHIPPED**. warehouse-outbound then marks its order
SHIPPED and order management records the fulfillment as shipped.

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

## Roles

| Permission | What | Roles (plus `tenant-admin`) |
|---|---|---|
| SHIP | choose the carrier service, weigh, book, put on the manifest | warehouse-associate, warehouse-supervisor, warehouse-manager |
| SUPERVISE | void a booking, close a manifest, resolve shipping exceptions | warehouse-supervisor, warehouse-manager |

Everyone of the tenant reads. Writes need one of the writer roles at the URL level first (a viewer or an order manager gets
`403 ACCESS_DENIED`). Platform staff read any tenant with `X-Tenant-Id` (without it they see the platform's own scope,
which holds no shipments) and cannot ship (`422 NO_SHIPMENTS_IN_TEMPLATE`). A tenant not registered here gets
`403 TENANT_NOT_PROVISIONED`.

## API (`/api/v1`, bearer token with audience `scm-shipping-service`)

| Method | Path | |
|---|---|---|
| GET | `/dashboard` | shipments by status, open / closed manifests, open exceptions |
| GET | `/shipments?status=&facility=&carrier=&q=` | newest first |
| GET | `/shipments/{number}` · `/shipments/by-outbound/{outboundNumber}` | the shipment with ship-to, lines, packages (weight, contents, labels, tracking, manifest), bookings, confirmation, exceptions, history; ETag |
| PUT | `/shipments/{number}/carrier` | `{"carrierCode","serviceCode"}` |
| POST | `/shipments/{number}/packages/{packageCode}/weight` | `{"weight","weightUom"}` |
| POST | `/shipments/{number}/book` · `/void-booking` · `/manifest` | void takes `{"comment"}` |
| POST | `/shipments/{number}/exceptions/{id}/resolve` | `{"comment"}` |
| GET | `/manifests?status=&carrier=&q=` · `/manifests/{number}` | the manifest with its shipments, packages, tracking numbers, total kg |
| POST | `/manifests/{number}/close` | `{"comment"}` |
| GET | `/shipping-exceptions` | open exceptions, newest first |
| GET | `/carriers/{code}/services` | carrier-master's services of a carrier, with `bookable` |
| GET | `/me` · `/tenants` | caller capabilities; tenants (platform staff) |

Errors are RFC 9457 problem+json with an `errorCode`. OpenAPI: `/swagger-ui.html`.

## POC shortcuts (documented on purpose)

- **Parcel core only.** The schema also has tables for truck loads and stops (`shipping_load`, `load_stop`,
  `load_shipment`, `load_package`, `loading_task`, `loading_confirmation`, `load_verification`, `load_departure`), trailer
  seals (`trailer_seal`), documents (`shipping_document`), ASNs to the customer (`shipment_asn`), reversals and
  reconciliation (`ship_reversal`, `ship_reconciliation`), dock staging (`staging_assignment`, `active_package_claim`) and
  an inventory command log (`ship_inventory_command`). They exist for later and are not used.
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
remote/       RemoteServices (client credentials: carrier profile from carrier-master)
tenant/       TenantContext (read / operate), TenantSyncListener, TenantRegistry, InboxEvent
change/       ChangeRecorder (business_audit + outbox), BusinessAudit
outbox/       OutboxRelay (domain event + audit envelope), AuditEnvelopes
api/          ShippingController, PlatformController (me, tenants)
ui/           HomeUiController (overview, scope, tenants, me, guide), ShippingUiController (shipments, manifests, exceptions)
db/migration  V1 schema (= database/scm_shipping_db.sql), V2 platform tenant, V3 append-only history and confirmations
db/seed-dev   R__dev_tenants (ACME, GLOBEX) - local profile only
```

Generated by `tools/codegen/gen-shipping-*.py` (see `tools/codegen/README.md`). Runbook: `RUNBOOK.md`.
