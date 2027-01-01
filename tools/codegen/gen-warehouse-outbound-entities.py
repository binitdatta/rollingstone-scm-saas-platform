#!/usr/bin/env python3
"""Generates the JPA entities of warehouse-outbound-service: package outbound (scm_warehouse_outbound_order_db: outbound
orders, lines, holds, release to picking, allocation and shipment projections, cancellations, shortages) and package
picking (scm_picking_db, mapped by catalog: pick runs, batches, work, lines, containers, confirmations, short picks,
hand-offs, exceptions, history, the inventory command log). Reuses the column/entity helpers of
tools/codegen/gen-purchase-order-entities.py. PickStrategy (model/) is written by hand. arg: service dir.

    python3 tools/codegen/gen-warehouse-outbound-entities.py platform-services/warehouse-outbound-service
"""
import os, sys
HERE = os.path.dirname(os.path.abspath(__file__))
src = open(os.environ.get("PO_GEN", os.path.join(HERE, "gen-purchase-order-entities.py"))).read()
src = src[:src.index('\nQ = "    "')]
src = src.replace('BASE = sys.argv[1] + "/src/main/java/com/rollingstone/scm/purchaseorder"', 'BASE = sys.argv[1] + "/src/main/java/com/rollingstone/scm/warehouseoutbound"')
src = src.replace('PKG = "com.rollingstone.scm.purchaseorder"', 'PKG = "com.rollingstone.scm.warehouseoutbound"')
exec(src)
PICK = '", catalog = "scm_picking_db'   # @Table(name = "x", catalog = "scm_picking_db"): MySQL calls a database a catalog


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


ORDER_STATUS = ["RECEIVED", "RELEASED", "PICKING", "PICKED", "STAGED", "SHIPPED", "SHORTED", "CANCELLED"]
LINE_STATUS = ["OPEN", "RELEASED", "PICKING", "PICKED", "SHORT", "SHIPPED", "CANCELLED"]

# ============================================================================== outbound orders (scm_warehouse_outbound_order_db)

gen("outbound", "OutboundOrder", "outbound_order", """ * What one facility must ship for one released fulfillment order of order-management-service (fulfillment_ref = its
 * fulfillment number, source_command_id = the hand-off's command id, so a redelivered FulfillmentReleased event is
 * recognised). Owner = the selling legal entity, also the inventory owner of the reserved stock. RECEIVED -> RELEASED
 * (pick run built) -> PICKING -> PICKED -> STAGED (every picked container handed off) -> SHIPPED (stand-in until
 * shipping-service); SHORTED when nothing could be picked; CANCELLED.""",
    [("facility_ref", "str:64", "nf"), ("owner_ref", "str:64", "nf"), ("outbound_number", "str:64", "nf"), ("source_order_ref", "str:64", "nf"),
     ("source_command_id", "bin:16", "nf"), ("service_level", "str:64", ""), ("source_system", "str:64", "nf"), ("fulfillment_ref", "str:64", "nf"),
     ("order_type", "str:64", "nf"), ("channel_code", "str:64", "n"), ("destination_type", "str:64", "n"), ("destination_ref", "str:64", ""),
     ("priority", "int", "n"), ("status", "enum:Status", "n"), ("ship_by", "instant", ""), ("delivery_by", "instant", ""),
     ("partial_allowed", "bool", "n"), ("comment", "str:1000", "")],
    ["facility_ref", "owner_ref", "outbound_number", "source_order_ref", "source_command_id", "source_system", "fulfillment_ref", "order_type"],
    enums={"Status": ORDER_STATUS},
    repo="""        Optional<OutboundOrder> findByTenantIdAndOutboundNumber(String tenantId, String outboundNumber);

        Optional<OutboundOrder> findByTenantIdAndId(String tenantId, Long id);

        Optional<OutboundOrder> findByTenantIdAndSourceCommandId(String tenantId, byte[] sourceCommandId);

        Optional<OutboundOrder> findByTenantIdAndSourceSystemAndFulfillmentRef(String tenantId, String sourceSystem, String fulfillmentRef);

        long countByTenantId(String tenantId);

        long countByTenantIdAndStatus(String tenantId, Status status);

""" + lock("OutboundOrder") + search("OutboundOrder", " and (:status is null or e.status = :status) and (:facility is null or e.facilityRef = :facility)"
        " and (:q is null or lower(e.outboundNumber) like :q or lower(e.sourceOrderRef) like :q or lower(e.fulfillmentRef) like :q or lower(e.destinationRef) like :q)",
        '@Param("status") Status status, @Param("facility") String facility, @Param("q") String q'))

gen("outbound", "OutboundLine", "outbound_line", """ * One order line of an outbound order. Quantities in the item's base unit (base_uom), the unit inventory counts;
 * uom_code / base_units_per_uom say how order-management counts it. requested = picked + short + cancelled + still
 * open; shipped never exceeds picked. allocation_key is the inventory allocation that holds its stock.""",
    [("order_id", "long", "nf"), ("line_number", "int", "nf"), ("order_line_number", "int", "nf"), ("allocation_key", "str:64", "nf"),
     ("uom_code", "str:64", "nf"), ("base_units_per_uom", "dec", "nf"), ("fulfillment_line_ref", "long", "f"), ("item_ref", "str:64", "nf"),
     ("requested_qty", "dec", "nf"), ("cancelled_qty", "dec", "n"), ("shipped_qty", "dec", "n"), ("picked_qty", "dec", "n"), ("short_qty", "dec", "n"),
     ("base_uom", "str:64", "nf"), ("status", "enum:Status", "n")],
    ["order_id", "line_number", "order_line_number", "allocation_key", "uom_code", "base_units_per_uom", "fulfillment_line_ref", "item_ref",
     "requested_qty", "base_uom"], enums={"Status": LINE_STATUS},
    repo="""        List<OutboundLine> findByTenantIdAndOrderIdOrderByLineNumber(String tenantId, Long orderId);

        Optional<OutboundLine> findByTenantIdAndId(String tenantId, Long id);

        Optional<OutboundLine> findByTenantIdAndOrderIdAndLineNumber(String tenantId, Long orderId, Integer lineNumber);

""" + lock("OutboundLine"))

gen("outbound", "OutboundAddress", "outbound_address", " * Where an outbound order goes (role SHIP_TO), as order management sent it.",
    [("order_id", "long", "nf"), ("role_code", "str:64", "nf"), ("recipient", "str:200", "nf"), ("line1", "str:200", "nf"), ("line2", "str:200", "f"),
     ("city", "str:200", "nf"), ("subdivision", "str:64", "f"), ("postal_code", "str:64", "f"), ("country_code", "char:2", "nf")],
    ["order_id", "role_code", "recipient", "line1", "line2", "city", "subdivision", "postal_code", "country_code"],
    repo="        List<OutboundAddress> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);\n")

gen("outbound", "OutboundHold", "outbound_hold", """ * A warehouse hold on an outbound order (MANUAL, QUALITY, CUSTOMER, CARRIER): while one is ACTIVE the order is not
 * released to picking, nothing is picked on it and it is not shipped.""",
    [("order_id", "long", "nf"), ("hold_type", "str:64", "nf"), ("reason_code", "str:64", "nf"), ("comment", "str:1000", "f"),
     ("status", "enum:Status", "n"), ("released_at", "instant", "")],
    ["order_id", "hold_type", "reason_code", "comment"], enums={"Status": ["ACTIVE", "RELEASED"]},
    repo="""        List<OutboundHold> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        boolean existsByTenantIdAndOrderIdAndStatus(String tenantId, Long orderId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);
""")

gen("outbound", "OutboundStatusHistory", "outbound_status_history", " * Every status change of an outbound order (append-only).",
    [("order_id", "long", "nf"), ("from_status", "str:64", "f"), ("to_status", "str:64", "nf"), ("occurred_at", "instant", "nf"),
     ("reason_code", "str:64", "f"), ("comment", "str:1000", "f")],
    ["order_id", "from_status", "to_status", "occurred_at", "reason_code", "comment"],
    repo="        List<OutboundStatusHistory> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);\n")

gen("outbound", "OutboundLineStatusHistory", "outbound_line_status_history", " * Every status change of an outbound line (append-only).",
    [("line_id", "long", "nf"), ("from_status", "str:64", "f"), ("to_status", "str:64", "nf"), ("occurred_at", "instant", "nf")],
    ["line_id", "from_status", "to_status", "occurred_at"],
    repo="        List<OutboundLineStatusHistory> findByTenantIdAndLineIdInOrderById(String tenantId, Collection<Long> lineIds);\n")

gen("outbound", "ReleaseEligibility", "release_eligibility", """ * Each check whether an outbound order may be released to picking: eligible or the reason it may not
 * (ON_HOLD, NOTHING_OPEN, WRONG_STATUS). policy_version names the rules that were applied.""",
    [("order_id", "long", "nf"), ("evaluated_at", "instant", "nf"), ("eligible", "bool", "nf"), ("reason_code", "str:64", "f"),
     ("policy_version", "int", "nf")],
    ["order_id", "evaluated_at", "eligible", "reason_code", "policy_version"],
    repo="        List<ReleaseEligibility> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);\n")

gen("outbound", "ReleaseRequest", "release_request", """ * A release of an outbound order to picking (release_key makes a retried request count once): the pick run it built
 * is in scm_picking_db (pick_run.release_request_ref).""",
    [("order_id", "long", "nf"), ("release_key", "str:64", "nf"), ("status", "str:64", "n"), ("release_mode", "str:64", "nf"),
     ("requested_at", "instant", "nf"), ("accepted_at", "instant", "")],
    ["order_id", "release_key", "release_mode", "requested_at"],
    repo="""        List<ReleaseRequest> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        Optional<ReleaseRequest> findByTenantIdAndReleaseKey(String tenantId, String releaseKey);
""")

gen("outbound", "ReleaseLine", "release_line", " * How much of a line a release passed to picking (base unit).",
    [("order_id", "long", "nf"), ("request_id", "long", "nf"), ("line_id", "long", "nf"), ("release_qty", "dec", "nf"), ("status", "str:64", "n")],
    ["order_id", "request_id", "line_id", "release_qty"],
    repo="        List<ReleaseLine> findByTenantIdAndRequestIdOrderById(String tenantId, Long requestId);\n")

gen("outbound", "AllocationProjection", "allocation_projection", """ * What inventory holds for a line, mirrored from inventory's own answers (GET at release, every issue and release
 * after): allocated (reserved), consumed (issued) and released, base unit. source_version counts the answers taken.""",
    [("line_id", "long", "nf"), ("allocation_ref", "long", "nf"), ("allocation_key", "str:64", "nf"), ("allocated_qty", "dec", "n"),
     ("consumed_qty", "dec", "n"), ("released_qty", "dec", "n"), ("status", "str:64", "n"), ("source_version", "long", "n")],
    ["line_id", "allocation_ref", "allocation_key"],
    repo="""        List<AllocationProjection> findByTenantIdAndLineIdInOrderById(String tenantId, Collection<Long> lineIds);

        Optional<AllocationProjection> findByTenantIdAndLineIdAndAllocationRef(String tenantId, Long lineId, Long allocationRef);

        List<AllocationProjection> findByTenantIdAndAllocationKey(String tenantId, String allocationKey);
""")

gen("outbound", "ShipmentProjection", "shipment_projection", """ * A shipment of an outbound order. Recorded by the stand-in ship until shipping-service exists, which will own
 * shipments and feed this projection.""",
    [("order_id", "long", "nf"), ("shipment_ref", "str:64", "nf"), ("status", "str:64", "n"), ("carrier_ref", "str:64", ""),
     ("tracking_number", "str:100", ""), ("shipped_at", "instant", "")],
    ["order_id", "shipment_ref"],
    repo="        List<ShipmentProjection> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);\n")

gen("outbound", "ShipmentLineProjection", "shipment_line_projection", " * How much of a line left in a shipment (append-only; source_event_id makes it count once).",
    [("order_id", "long", "nf"), ("shipment_id", "long", "nf"), ("line_id", "long", "nf"), ("source_event_id", "bin:16", "nf"),
     ("quantity_delta", "dec", "nf"), ("occurred_at", "instant", "nf")],
    ["order_id", "shipment_id", "line_id", "source_event_id", "quantity_delta", "occurred_at"],
    repo="        List<ShipmentLineProjection> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);\n")

gen("outbound", "OutboundCancellation", "outbound_cancellation", """ * Quantity of a line the warehouse will not pick (cancelled before release to picking). command_id is the RELEASE
 * command that gives its reservation back to inventory; order-management hears of it once inventory confirmed.""",
    [("line_id", "long", "nf"), ("command_id", "bin:16", "nf"), ("quantity", "dec", "nf"), ("status", "enum:Status", "n"),
     ("reason_code", "str:64", "nf"), ("comment", "str:1000", "f")],
    ["line_id", "command_id", "quantity", "reason_code", "comment"], enums={"Status": ["PENDING_RELEASE", "RELEASED", "FAILED"]},
    repo="""        List<OutboundCancellation> findByTenantIdAndLineIdInOrderById(String tenantId, Collection<Long> lineIds);

        Optional<OutboundCancellation> findByTenantIdAndId(String tenantId, Long id);
""")

gen("outbound", "OutboundShortage", "outbound_shortage", """ * Quantity of a line that could not be picked (a short pick, or nothing reserved for it when the pick run was built).
 * REPORTED once inventory released the reservation and order-management was told (it backorders the quantity).""",
    [("line_id", "long", "nf"), ("shortage_qty", "dec", "nf"), ("reason_code", "str:64", "nf"), ("status", "enum:Status", "n"),
     ("resolution_code", "str:64", ""), ("short_pick_ref", "long", "f")],
    ["line_id", "shortage_qty", "reason_code", "short_pick_ref"], enums={"Status": ["OPEN", "REPORTED"]},
    repo="""        List<OutboundShortage> findByTenantIdAndLineIdInOrderById(String tenantId, Collection<Long> lineIds);

        Optional<OutboundShortage> findByTenantIdAndShortPickRef(String tenantId, Long shortPickRef);
""")

# ============================================================================== picking (scm_picking_db)

gen("picking", "PickRun", "pick_run" + PICK, """ * The picking of one released outbound order (DISCRETE strategy): its batches, work and containers.
 * OPEN -> IN_PROGRESS (first pick) -> COMPLETED (every pick line picked or short); CANCELLED.""",
    [("facility_ref", "str:64", "nf"), ("wave_ref", "long", "f"), ("strategy_id", "long", "nf"), ("outbound_order_ref", "long", "nf"),
     ("release_request_ref", "long", "f"), ("run_number", "str:100", "nf"), ("status", "enum:Status", "n"), ("started_at", "instant", ""),
     ("completed_at", "instant", "")],
    ["facility_ref", "wave_ref", "strategy_id", "outbound_order_ref", "release_request_ref", "run_number"],
    enums={"Status": ["OPEN", "IN_PROGRESS", "COMPLETED", "CANCELLED"]},
    repo="""        Optional<PickRun> findByTenantIdAndRunNumber(String tenantId, String runNumber);

        List<PickRun> findByTenantIdAndOutboundOrderRefOrderById(String tenantId, Long outboundOrderRef);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndStrategyIdAndStatusIn(String tenantId, Long strategyId, Collection<Status> statuses);

""" + lock("PickRun"))

gen("picking", "PickBatch", "pick_batch" + PICK, " * A group of pick work of a run (one per run for DISCRETE picking; zones later).",
    [("run_id", "long", "nf"), ("batch_number", "str:100", "nf"), ("zone_ref", "str:64", "f"), ("priority", "int", "n"), ("status", "enum:Status", "n")],
    ["run_id", "batch_number", "zone_ref"], enums={"Status": ["OPEN", "IN_PROGRESS", "COMPLETED", "CANCELLED"]},
    repo="        List<PickBatch> findByTenantIdAndRunIdOrderById(String tenantId, Long runId);\n")

gen("picking", "PickWork", "pick_work" + PICK, """ * What a picker does at one source location: its pick lines, walked in sequence_no order. OPEN -> ASSIGNED (claimed
 * by worker_subject) -> IN_PROGRESS -> COMPLETED (every line picked or short); CANCELLED.""",
    [("batch_id", "long", "nf"), ("task_ref", "long", ""), ("work_number", "str:100", "nf"), ("facility_ref", "str:64", "nf"),
     ("sequence_no", "int", "nf"), ("worker_subject", "str:255", ""), ("status", "enum:Status", "n"), ("source_location_ref", "str:64", "nf"),
     ("priority", "int", "n"), ("assigned_at", "instant", ""), ("completed_at", "instant", "")],
    ["batch_id", "work_number", "facility_ref", "sequence_no", "source_location_ref"],
    enums={"Status": ["OPEN", "ASSIGNED", "IN_PROGRESS", "COMPLETED", "CANCELLED"]},
    repo="""        Optional<PickWork> findByTenantIdAndWorkNumber(String tenantId, String workNumber);

        List<PickWork> findByTenantIdAndBatchIdInOrderBySequenceNo(String tenantId, Collection<Long> batchIds);

        long countByTenantIdAndStatus(String tenantId, Status status);

""" + lock("PickWork") + search("PickWork", " and (:status is null or e.status = :status) and (:facility is null or e.facilityRef = :facility)"
        " and (:worker is null or e.workerSubject = :worker) and (:q is null or lower(e.workNumber) like :q or lower(e.sourceLocationRef) like :q)",
        '@Param("status") Status status, @Param("facility") String facility, @Param("worker") String worker, @Param("q") String q'))

gen("picking", "PickLine", "pick_line" + PICK, """ * Take expected_qty (base unit) of an item from one reserved inventory balance (balance_ref: location, lot, LPN) for
 * one outbound line. picked + short never exceed expected. OPEN -> PARTIALLY_PICKED -> PICKED (done, something
 * picked) or SHORT (done, nothing picked); CANCELLED.""",
    [("work_id", "long", "nf"), ("outbound_line_ref", "long", "nf"), ("outbound_order_ref", "long", "nf"), ("order_line_number", "int", "nf"),
     ("allocation_key", "str:64", "nf"), ("balance_ref", "long", "nf"), ("item_ref", "str:64", "nf"), ("owner_ref", "str:64", "nf"),
     ("location_ref", "str:64", "nf"), ("lot_code", "str:64", "f"), ("lpn", "str:64", "f"), ("serial_required", "bool", "n"), ("uom", "str:64", "nf"), ("expected_qty", "dec", "nf"),
     ("picked_qty", "dec", "n"), ("short_qty", "dec", "n"), ("status", "enum:Status", "n")],
    ["work_id", "outbound_line_ref", "outbound_order_ref", "order_line_number", "allocation_key", "balance_ref", "item_ref", "owner_ref",
     "location_ref", "lot_code", "lpn", "uom", "expected_qty"],
    enums={"Status": ["OPEN", "PARTIALLY_PICKED", "PICKED", "SHORT", "CANCELLED"]},
    repo="""        List<PickLine> findByTenantIdAndWorkIdOrderById(String tenantId, Long workId);

        List<PickLine> findByTenantIdAndWorkIdInOrderById(String tenantId, Collection<Long> workIds);

        List<PickLine> findByTenantIdAndOutboundOrderRefOrderById(String tenantId, Long outboundOrderRef);

        Optional<PickLine> findByTenantIdAndId(String tenantId, Long id);

""" + lock("PickLine"))

gen("picking", "PickContainer", "pick_container" + PICK, """ * A tote or carton a picker fills for one run (barcode as scanned). OPEN while it is filled, HANDED_OFF once it is
 * put down at staging.""",
    [("run_id", "long", "nf"), ("container_ref", "long", ""), ("barcode", "str:100", "nf"), ("container_type", "str:64", "nf"),
     ("status", "enum:Status", "n"), ("outbound_order_ref", "long", "f")],
    ["run_id", "barcode", "container_type", "outbound_order_ref"], enums={"Status": ["OPEN", "HANDED_OFF"]},
    repo="""        Optional<PickContainer> findByTenantIdAndRunIdAndBarcode(String tenantId, Long runId, String barcode);

        List<PickContainer> findByTenantIdAndRunIdOrderById(String tenantId, Long runId);

        List<PickContainer> findByTenantIdAndBarcodeAndStatus(String tenantId, String barcode, Status status);

        Optional<PickContainer> findByTenantIdAndId(String tenantId, Long id);

""" + lock("PickContainer"))

gen("picking", "PickConfirmation", "pick_confirmation" + PICK, """ * A quantity picked from a pick line's balance into a container (confirmation_uuid: counted once). PENDING_ISSUE
 * until inventory confirms the ISSUE command written with it; ISSUED, or FAILED when inventory refused it.""",
    [("pick_line_id", "long", "nf"), ("session_id", "long", "f"), ("container_id", "long", "nf"), ("confirmation_uuid", "bin:16", "nf"),
     ("qty", "dec", "nf"), ("source_hu_ref", "str:64", "f"), ("lot_ref", "str:64", "f"), ("confirmed_at", "instant", "nf"), ("status", "enum:Status", "n")],
    ["pick_line_id", "session_id", "container_id", "confirmation_uuid", "qty", "source_hu_ref", "lot_ref", "confirmed_at"],
    enums={"Status": ["PENDING_ISSUE", "ISSUED", "FAILED"]},
    repo="""        List<PickConfirmation> findByTenantIdAndPickLineIdInOrderById(String tenantId, Collection<Long> pickLineIds);

        List<PickConfirmation> findByTenantIdAndContainerIdOrderById(String tenantId, Long containerId);

        Optional<PickConfirmation> findByTenantIdAndId(String tenantId, Long id);
""")

gen("picking", "PickSerial", "pick_serial" + PICK, """ * One serial-numbered unit of a pick. PICKED while it is in the tote and inventory has not booked it out yet (the database
 * lets a unit be PICKED once only), ISSUED afterwards.""",
    [("confirmation_id", "long", "nf"), ("item_ref", "str:64", "nf"), ("owner_ref", "str:64", "nf"), ("serial_number", "str:255", "nf"), ("status", "enum:Status", "n")],
    ["confirmation_id", "item_ref", "owner_ref", "serial_number"], enums={"Status": ["PICKED", "ISSUED"]},
    repo="""        List<PickSerial> findByTenantIdAndConfirmationIdOrderById(String tenantId, Long confirmationId);

        List<PickSerial> findByTenantIdAndConfirmationIdInOrderById(String tenantId, Collection<Long> confirmationIds);

        List<PickSerial> findByTenantIdAndOwnerRefAndItemRefAndStatusAndSerialNumberIn(String tenantId, String ownerRef, String itemRef, Status status,
                                                                                       Collection<String> serialNumbers);
""")

gen("picking", "ShortPick", "short_pick" + PICK, """ * Quantity of a pick line that is not there (reason: NOT_FOUND, DAMAGED, NOT_RESERVED ...). PENDING_RELEASE until
 * inventory confirms the RELEASE command that gives the reservation of that balance back; RELEASED, or FAILED.""",
    [("pick_line_id", "long", "nf"), ("shortage_uuid", "bin:16", "nf"), ("reason_code", "str:64", "nf"), ("qty", "dec", "nf"),
     ("resolution", "str:64", "n"), ("status", "enum:Status", "n"), ("comment", "str:1000", "f")],
    ["pick_line_id", "shortage_uuid", "reason_code", "qty", "comment"], enums={"Status": ["PENDING_RELEASE", "RELEASED", "FAILED"]},
    repo="""        List<ShortPick> findByTenantIdAndPickLineIdInOrderById(String tenantId, Collection<Long> pickLineIds);

        Optional<ShortPick> findByTenantIdAndId(String tenantId, Long id);
""")

gen("picking", "PickHandoff", "pick_handoff" + PICK, " * A container put down at a staging location for the next step (target_domain SHIPPING).",
    [("container_id", "long", "nf"), ("handoff_uuid", "bin:16", "nf"), ("destination_location_ref", "str:64", "nf"), ("target_domain", "str:64", "nf"),
     ("status", "str:64", "n"), ("handed_at", "instant", "")],
    ["container_id", "handoff_uuid", "destination_location_ref", "target_domain"],
    repo="        List<PickHandoff> findByTenantIdAndContainerIdInOrderById(String tenantId, Collection<Long> containerIds);\n")

gen("picking", "PickHandoffLine", "pick_handoff_line" + PICK, " * What a hand-off carried: each confirmation in the container and its quantity (append-only).",
    [("handoff_id", "long", "nf"), ("confirmation_id", "long", "nf"), ("qty", "dec", "nf")],
    ["handoff_id", "confirmation_id", "qty"],
    repo="        List<PickHandoffLine> findByTenantIdAndHandoffIdInOrderById(String tenantId, Collection<Long> handoffIds);\n")

gen("picking", "PickException", "pick_exception" + PICK, """ * Something on pick work a supervisor must look at (inventory refused an issue or a release ...). OPEN until
 * RESOLVED.""",
    [("work_id", "long", "nf"), ("pick_line_id", "long", "f"), ("reason_code", "str:64", "nf"), ("detail", "str:1000", "n"),
     ("status", "enum:Status", "n"), ("resolved_at", "instant", "")],
    ["work_id", "pick_line_id", "reason_code"], enums={"Status": ["OPEN", "RESOLVED"]},
    repo="""        List<PickException> findByTenantIdAndWorkIdInOrderById(String tenantId, Collection<Long> workIds);

        List<PickException> findByTenantIdAndPickLineIdAndStatus(String tenantId, Long pickLineId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);
""")

gen("picking", "PickStatusHistory", "pick_status_history" + PICK, " * Every status change of pick work and who made it (append-only).",
    [("work_id", "long", "nf"), ("from_status", "str:64", "f"), ("to_status", "str:64", "nf"), ("occurred_at", "instant", "nf"),
     ("actor_subject", "str:255", "nf"), ("reason_code", "str:64", "f")],
    ["work_id", "from_status", "to_status", "occurred_at", "actor_subject", "reason_code"],
    repo="        List<PickStatusHistory> findByTenantIdAndWorkIdInOrderById(String tenantId, Collection<Long> workIds);\n")

gen("picking", "PickInventoryCommand", "pick_inventory_command" + PICK, """ * The command log to inventory-service, written in the same transaction as the pick: ISSUE (a confirmation: take the
 * picked quantity of that balance off hand) or RELEASE (a short pick or a cancelled line: give the reservation back,
 * on one balance when balance_ref is set). Base unit. command_uuid is sent as the Idempotency-Key, so resending is
 * safe. PENDING rows are sent by InventoryDispatcher until CONFIRMED; a refusal (4xx) or too many attempts makes them
 * FAILED until a warehouse supervisor resends them.""",
    [("confirmation_id", "long", "f"), ("short_pick_id", "long", "f"), ("cancellation_ref", "long", "f"), ("outbound_order_ref", "long", "nf"),
     ("outbound_line_ref", "long", "nf"), ("allocation_key", "str:64", "nf"), ("balance_ref", "long", "f"), ("quantity", "dec", "nf"),
     ("on_behalf_of", "str:255", "f"), ("command_uuid", "bin:16", "nf"), ("command_type", "enum:Type", "nf"), ("status", "enum:Status", "n"),
     ("inventory_transaction_ref", "long", ""), ("requested_at", "instant", "nf"), ("completed_at", "instant", ""), ("target_reference", "str:64", ""),
     ("attempts", "int", "n"), ("last_error", "str:1000", ""), ("next_attempt_at", "instant", "")],
    ["confirmation_id", "short_pick_id", "cancellation_ref", "outbound_order_ref", "outbound_line_ref", "allocation_key", "balance_ref", "quantity",
     "on_behalf_of", "command_uuid", "command_type", "requested_at"],
    enums={"Type": ["ISSUE", "RELEASE"], "Status": ["PENDING", "CONFIRMED", "FAILED"]},
    repo="""        List<PickInventoryCommand> findByTenantIdAndOutboundOrderRefOrderById(String tenantId, Long outboundOrderRef);

        List<PickInventoryCommand> findByTenantIdAndOutboundOrderRefAndStatus(String tenantId, Long outboundOrderRef, Status status);

        java.util.Optional<PickInventoryCommand> findByTenantIdAndConfirmationId(String tenantId, Long confirmationId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        Page<PickInventoryCommand> findByTenantIdAndStatus(String tenantId, Status status, Pageable pageable);

""" + due("PickInventoryCommand") + lock("PickInventoryCommand"))

print("entities written")
