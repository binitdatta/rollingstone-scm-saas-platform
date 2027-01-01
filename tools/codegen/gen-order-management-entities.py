#!/usr/bin/env python3
"""Generates the JPA entities of order-management-service (package order: orders, delivery groups, reservations,
fulfillment, the inventory command log). Reuses the column/entity helpers of tools/codegen/gen-purchase-order-entities.py.
SalesChannel (model/) is written by hand. arg: service dir.

    python3 tools/codegen/gen-order-management-entities.py platform-services/order-management-service
"""
import os, sys
HERE = os.path.dirname(os.path.abspath(__file__))
src = open(os.environ.get("PO_GEN", os.path.join(HERE, "gen-purchase-order-entities.py"))).read()
src = src[:src.index('\nQ = "    "')]
src = src.replace('BASE = sys.argv[1] + "/src/main/java/com/rollingstone/scm/purchaseorder"', 'BASE = sys.argv[1] + "/src/main/java/com/rollingstone/scm/ordermanagement"')
src = src.replace('PKG = "com.rollingstone.scm.purchaseorder"', 'PKG = "com.rollingstone.scm.ordermanagement"')
exec(src)


def search(name, extra_where, params):
    return ("        @Query(\"select e from %s e where e.tenantId = :tenantId%s\")\n        Page<%s> search(@Param(\"tenantId\") String tenantId, %s, Pageable pageable);\n"
            % (name, extra_where, name, params))


def lock(name):
    return ("        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)\n"
            "        @Query(\"select e from %s e where e.id = :id\")\n        %s lockById(@Param(\"id\") Long id);\n" % (name, name))


def due(name):
    return ("        /** Commands still to send, oldest first, across tenants (the dispatcher's work list). */\n"
            "        @Query(\"select e from %s e where e.status = :status and (e.nextAttemptAt is null or e.nextAttemptAt <= :now) order by e.id\")\n"
            "        List<%s> due(@Param(\"status\") Status status, @Param(\"now\") java.time.Instant now, Pageable pageable);\n" % (name, name))


ORDER_STATUS = ["DRAFT", "PLACED", "ALLOCATED", "PARTIALLY_ALLOCATED", "BACKORDERED", "RELEASED", "PARTIALLY_SHIPPED", "SHIPPED", "CLOSED", "CANCELLED"]
LINE_STATUS = ["OPEN", "ALLOCATING", "ALLOCATED", "PARTIALLY_ALLOCATED", "BACKORDERED", "RELEASED", "PARTIALLY_SHIPPED", "SHIPPED", "CANCELLED"]

gen("order", "OrderHeader", "order_header", """ * A customer order taken through a sales channel: who buys (customer code), which legal entity sells (also the
 * inventory owner of the stock reserved for it), in which currency, and its totals (grand = subtotal + tax + freight
 * - discount). DRAFT while it is being taken; placing it reserves stock through the inventory command log.""",
    [("order_number", "str:64", "nf"), ("channel_id", "long", "n"), ("customer_ref", "str:64", ""), ("organization_ref", "str:64", "n"),
     ("order_type", "str:64", "n"), ("currency_code", "char:3", "n"), ("status", "enum:Status", "n"), ("placed_at", "instant", "n"),
     ("subtotal", "dec", "n"), ("tax_total", "dec", "n"), ("freight_total", "dec", "n"), ("discount_total", "dec", "n"),
     ("grand_total", "dec", "n"), ("revision", "int", "n"), ("comment", "str:1000", "")],
    ["order_number"], enums={"Status": ORDER_STATUS},
    repo="""        Optional<OrderHeader> findByTenantIdAndOrderNumber(String tenantId, String orderNumber);

        Optional<OrderHeader> findByTenantIdAndId(String tenantId, Long id);

        boolean existsByTenantIdAndOrderNumber(String tenantId, String orderNumber);

        long countByTenantId(String tenantId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndChannelIdAndStatusNotIn(String tenantId, Long channelId, Collection<Status> statuses);

""" + lock("OrderHeader") + search("OrderHeader", " and (:status is null or e.status = :status) and (:channel is null or e.channelId = :channel)"
        " and (:customer is null or e.customerRef = :customer) and (:q is null or lower(e.orderNumber) like :q or lower(e.customerRef) like :q)",
        '@Param("status") Status status, @Param("channel") Long channel, @Param("customer") String customer, @Param("q") String q'))

gen("order", "OrderLine", "order_line", """ * One item of an order, in the unit it was sold in (uom_code) with its conversion to the item's base unit, the unit
 * inventory keeps stock in. ordered = still open + cancelled + fulfilled (shipped).""",
    [("order_id", "long", "nf"), ("line_number", "int", "nf"), ("item_ref", "str:64", "n"), ("ordered_qty", "dec", "n"),
     ("cancelled_qty", "dec", "n"), ("fulfilled_qty", "dec", "n"), ("uom_code", "str:64", "n"), ("base_uom_code", "str:64", ""),
     ("base_units_per_uom", "dec", "n"), ("unit_price", "dec", "n"), ("status", "enum:Status", "n")],
    ["order_id", "line_number"], enums={"Status": LINE_STATUS},
    repo="""        List<OrderLine> findByTenantIdAndOrderIdOrderByLineNumber(String tenantId, Long orderId);

        Optional<OrderLine> findByTenantIdAndId(String tenantId, Long id);

        Optional<OrderLine> findByTenantIdAndOrderIdAndLineNumber(String tenantId, Long orderId, Integer lineNumber);

""" + lock("OrderLine"))

gen("order", "OrderAddress", "order_address", " * The ship-to or bill-to address of an order (one per role), as the customer gave it.",
    [("order_id", "long", "nf"), ("address_role", "str:64", "nf"), ("name", "str:200", "n"), ("line1", "str:200", "n"), ("line2", "str:200", ""),
     ("city", "str:200", "n"), ("subdivision", "str:64", ""), ("postal_code", "str:64", ""), ("country_code", "char:2", "n")],
    ["order_id", "address_role"], repo="        List<OrderAddress> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);\n")

gen("order", "OrderDeliveryGroup", "order_delivery_group", """ * Lines that ship together: from which facility (ship_from_facility_ref, where the stock is reserved), how
 * (fulfillment method, service level), when (requested window) and, for store delivery, to which facility.""",
    [("order_id", "long", "nf"), ("group_number", "int", "nf"), ("ship_from_facility_ref", "str:64", "n"), ("fulfillment_method", "str:64", "n"),
     ("destination_facility_ref", "str:64", ""), ("requested_start", "instant", ""), ("requested_end", "instant", ""), ("service_level", "str:64", "n")],
    ["order_id", "group_number"], repo="""        List<OrderDeliveryGroup> findByTenantIdAndOrderIdOrderByGroupNumber(String tenantId, Long orderId);

        Optional<OrderDeliveryGroup> findByTenantIdAndId(String tenantId, Long id);
""")

gen("order", "OrderLineDelivery", "order_line_delivery", " * How much of a line ships in a delivery group (a line may be split over groups).",
    [("order_id", "long", "nf"), ("line_id", "long", "nf"), ("group_id", "long", "nf"), ("quantity", "dec", "n")],
    ["order_id", "line_id", "group_id", "quantity"], repo="        List<OrderLineDelivery> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);\n")

gen("order", "OrderStatusHistory", "order_status_history", " * Every status change of an order (append-only).",
    [("order_id", "long", "nf"), ("old_status", "str:64", "f"), ("new_status", "str:64", "nf"), ("changed_at", "instant", "nf"),
     ("reason_code", "str:64", "f"), ("comment", "str:1000", "f")],
    ["order_id", "old_status", "new_status", "changed_at", "reason_code", "comment"],
    repo="        List<OrderStatusHistory> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);\n")

gen("order", "OrderHold", "order_hold", """ * A hold on an order (CREDIT, FRAUD, CUSTOMER, MANUAL): while one is ACTIVE nothing is released to the warehouse.""",
    [("order_id", "long", "nf"), ("hold_type", "str:64", "nf"), ("status", "enum:Status", "n"), ("reason_code", "str:64", "n"),
     ("comment", "str:1000", ""), ("released_at", "instant", "")],
    ["order_id", "hold_type"], enums={"Status": ["ACTIVE", "RELEASED"]},
    repo="""        List<OrderHold> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        boolean existsByTenantIdAndOrderIdAndStatus(String tenantId, Long orderId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);
""")

gen("order", "OrderRevision", "order_revision", " * The order as it was placed (revision 1) and after each change of a placed order (append-only, canonical JSON).",
    [("order_id", "long", "nf"), ("revision", "int", "nf"), ("snapshot", "json", "nf"), ("changed_at", "instant", "nf")],
    ["order_id", "revision", "snapshot", "changed_at"],
    repo="""        List<OrderRevision> findByTenantIdAndOrderIdOrderByRevision(String tenantId, Long orderId);

        Optional<OrderRevision> findByTenantIdAndOrderIdAndRevision(String tenantId, Long orderId, Integer revision);
""")

gen("order", "NetworkReservation", "network_reservation", """ * Stock reserved for one order line and delivery group, mirroring one allocation in inventory-service (reservation_key
 * = its allocationKey). Quantities in the item's base unit. PENDING until inventory answers; ALLOCATED,
 * PARTIALLY_ALLOCATED (the rest is backordered) or NOT_AVAILABLE (all backordered); RELEASED / ISSUED afterwards.""",
    [("order_line_id", "long", "nf"), ("group_id", "long", "nf"), ("facility_ref", "str:64", "nf"), ("owner_ref", "str:64", "nf"),
     ("item_ref", "str:64", "nf"), ("base_uom_code", "str:64", ""), ("requested_qty", "dec", "nf"), ("position_id", "long", ""),
     ("reservation_key", "str:64", "nf"), ("reserved_qty", "dec", "n"), ("released_qty", "dec", "n"), ("transferred_qty", "dec", "n"),
     ("issued_qty", "dec", "n"), ("inventory_allocation_ref", "long", ""), ("status", "enum:Status", "n"), ("expires_at", "instant", "")],
    ["order_line_id", "group_id", "facility_ref", "owner_ref", "item_ref", "base_uom_code", "requested_qty", "reservation_key"],
    enums={"Status": ["PENDING", "ALLOCATED", "PARTIALLY_ALLOCATED", "NOT_AVAILABLE", "RELEASED", "ISSUED", "FAILED"]},
    repo="""        List<NetworkReservation> findByTenantIdAndOrderLineIdInOrderById(String tenantId, Collection<Long> orderLineIds);

        List<NetworkReservation> findByTenantIdAndOrderLineIdOrderById(String tenantId, Long orderLineId);

        Optional<NetworkReservation> findByTenantIdAndReservationKey(String tenantId, String reservationKey);

        long countByTenantIdAndOrderLineId(String tenantId, Long orderLineId);

""" + lock("NetworkReservation"))

gen("order", "ReservationEvent", "reservation_event", """ * What inventory confirmed for a reservation (append-only): ALLOCATED, RELEASED or ISSUED and how much; event_id is
 * the command id, so a confirmation is recorded once.""",
    [("reservation_id", "long", "nf"), ("event_id", "bin:16", "nf"), ("event_type", "str:64", "nf"), ("quantity", "dec", "nf"), ("occurred_at", "instant", "nf")],
    ["reservation_id", "event_id", "event_type", "quantity", "occurred_at"],
    repo="""        List<ReservationEvent> findByTenantIdAndReservationIdInOrderById(String tenantId, Collection<Long> reservationIds);

        boolean existsByTenantIdAndEventId(String tenantId, byte[] eventId);
""")

gen("order", "OrderLineSerial", "order_line_serial", """ * A serial-numbered unit that left for an order line (append-only), as the warehouse reported it when it was picked.""",
    [("order_line_id", "long", "nf"), ("fulfillment_line_id", "long", "nf"), ("item_ref", "str:64", "nf"), ("serial_number", "str:200", "nf"), ("picked_at", "instant", "nf")],
    ["order_line_id", "fulfillment_line_id", "item_ref", "serial_number", "picked_at"],
    repo="""        List<OrderLineSerial> findByTenantIdAndOrderLineIdInOrderById(String tenantId, Collection<Long> orderLineIds);

        boolean existsByTenantIdAndFulfillmentLineIdAndSerialNumber(String tenantId, Long fulfillmentLineId, String serialNumber);
""")

gen("order", "FulfillmentOrder", "fulfillment_order", """ * What one facility is asked to ship for an order: the reserved quantities of one delivery group, released to the
 * warehouse. Until warehouse-outbound exists a warehouse user confirms the shipment here (stand-in).""",
    [("order_id", "long", "nf"), ("fulfillment_number", "str:64", "nf"), ("facility_ref", "str:64", "nf"), ("fulfillment_method", "str:64", "nf"),
     ("group_id", "long", "nf"), ("status", "enum:Status", "n"), ("release_at", "instant", ""), ("promise_at", "instant", "")],
    ["order_id", "fulfillment_number", "facility_ref", "fulfillment_method", "group_id"],
    enums={"Status": ["RELEASED", "PARTIALLY_SHIPPED", "SHIPPED", "CANCELLED"]},
    repo="""        Optional<FulfillmentOrder> findByTenantIdAndFulfillmentNumber(String tenantId, String fulfillmentNumber);

        List<FulfillmentOrder> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndOrderId(String tenantId, Long orderId);

""" + lock("FulfillmentOrder") + search("FulfillmentOrder", " and (:status is null or e.status = :status) and (:facility is null or e.facilityRef = :facility)"
        " and (:q is null or lower(e.fulfillmentNumber) like :q)",
        '@Param("status") Status status, @Param("facility") String facility, @Param("q") String q'))

gen("order", "FulfillmentLine", "fulfillment_line", " * One order line of a fulfillment order, in the order's unit, and how much of it has shipped.",
    [("order_id", "long", "nf"), ("fulfillment_id", "long", "nf"), ("order_line_id", "long", "nf"), ("reservation_id", "long", "f"),
     ("quantity", "dec", "n"), ("shipped_qty", "dec", "n"), ("status", "enum:Status", "n")],
    ["order_id", "fulfillment_id", "order_line_id", "reservation_id"], enums={"Status": ["OPEN", "PARTIALLY_SHIPPED", "SHIPPED", "CANCELLED"]},
    repo="""        List<FulfillmentLine> findByTenantIdAndFulfillmentIdOrderById(String tenantId, Long fulfillmentId);

        List<FulfillmentLine> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        Optional<FulfillmentLine> findByTenantIdAndId(String tenantId, Long id);

""" + lock("FulfillmentLine"))

gen("order", "FulfillmentDispatch", "fulfillment_dispatch", """ * The hand-off of a fulfillment order to the warehouse system (target WAREHOUSE_OUTBOUND). WAITING until that service
 * exists and accepts it; the FulfillmentReleased event carries the same command id.""",
    [("fulfillment_id", "long", "nf"), ("command_id", "bin:16", "nf"), ("target_system", "str:64", "nf"), ("status", "str:64", "n"),
     ("sent_at", "instant", ""), ("accepted_at", "instant", ""), ("external_fulfillment_ref", "long", "")],
    ["fulfillment_id", "command_id", "target_system"],
    repo="        List<FulfillmentDispatch> findByTenantIdAndFulfillmentIdOrderById(String tenantId, Long fulfillmentId);\n")

gen("order", "FulfillmentEvent", "fulfillment_event", " * What happened to a fulfillment order (released, shipped ...; append-only); source_event_id makes it count once.",
    [("fulfillment_id", "long", "nf"), ("fulfillment_line_id", "long", "f"), ("source_event_id", "bin:16", "nf"), ("event_type", "str:64", "nf"),
     ("quantity_delta", "dec", "nf"), ("occurred_at", "instant", "nf")],
    ["fulfillment_id", "fulfillment_line_id", "source_event_id", "event_type", "quantity_delta", "occurred_at"],
    repo="""        List<FulfillmentEvent> findByTenantIdAndFulfillmentIdOrderById(String tenantId, Long fulfillmentId);

        boolean existsByTenantIdAndSourceEventId(String tenantId, byte[] sourceEventId);
""")

gen("order", "OrderCancellation", "order_cancellation", """ * A cancelled quantity of an order line (request_key makes a retried request count once). What was reserved for it
 * is given back to inventory through the command log.""",
    [("order_line_id", "long", "nf"), ("request_key", "str:64", "nf"), ("quantity", "dec", "nf"), ("status", "str:64", "n"),
     ("reason_code", "str:64", "nf"), ("comment", "str:1000", "f"), ("requested_at", "instant", "nf"), ("resolved_at", "instant", "")],
    ["order_line_id", "request_key", "quantity", "reason_code", "comment", "requested_at"],
    repo="""        List<OrderCancellation> findByTenantIdAndOrderLineIdInOrderById(String tenantId, Collection<Long> orderLineIds);

        Optional<OrderCancellation> findByTenantIdAndRequestKey(String tenantId, String requestKey);
""")

gen("order", "Backorder", "backorder", """ * Quantity of a line (order unit) that inventory could not reserve when the order was placed. OPEN until it is
 * reserved again (ALLOCATED) or cancelled.""",
    [("order_line_id", "long", "nf"), ("group_id", "long", "nf"), ("quantity", "dec", "n"), ("expected_supply_at", "instant", ""),
     ("status", "enum:Status", "n")],
    ["order_line_id", "group_id", "quantity"], enums={"Status": ["OPEN", "ALLOCATED", "CANCELLED"]},
    repo="""        List<Backorder> findByTenantIdAndOrderLineIdInOrderById(String tenantId, Collection<Long> orderLineIds);

        long countByTenantIdAndStatus(String tenantId, Status status);

        Page<Backorder> findByTenantIdAndStatus(String tenantId, Status status, Pageable pageable);
""")

gen("order", "InventoryCommand", "inventory_command", """ * The command log to inventory-service, written in the same transaction as the order change: ALLOCATE (reserve),
 * RELEASE (give back) and ISSUE (shipped) for one reservation, quantities in the base unit (null = all still reserved).
 * command_id is sent as the Idempotency-Key, so resending is safe. PENDING rows are sent by InventoryDispatcher until
 * CONFIRMED; a refusal (4xx) or too many attempts makes them FAILED until an order manager resends them.""",
    [("order_id", "long", "nf"), ("reservation_id", "long", "nf"), ("fulfillment_line_id", "long", "f"), ("command_id", "bin:16", "nf"),
     ("command_type", "enum:Type", "nf"), ("quantity", "dec", "f"), ("status", "enum:Status", "n"), ("on_behalf_of", "str:255", "f"),
     ("result_qty", "dec", ""), ("target_reference", "str:64", ""), ("submitted_at", "instant", "nf"), ("confirmed_at", "instant", ""),
     ("attempts", "int", "n"), ("last_error", "str:1000", ""), ("next_attempt_at", "instant", "")],
    ["order_id", "reservation_id", "fulfillment_line_id", "command_id", "command_type", "quantity", "on_behalf_of", "submitted_at"],
    enums={"Type": ["ALLOCATE", "RELEASE", "ISSUE"], "Status": ["PENDING", "CONFIRMED", "FAILED"]},
    repo="""        List<InventoryCommand> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        List<InventoryCommand> findByTenantIdAndOrderIdAndStatus(String tenantId, Long orderId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);

        Page<InventoryCommand> findByTenantIdAndStatus(String tenantId, Status status, Pageable pageable);

""" + due("InventoryCommand") + lock("InventoryCommand"))

print("entities written")
