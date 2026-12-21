"""Generates the JPA entities of inbound-service (ASN tables in scm_asn_db, receiving tables in scm_inbound_db).
Reuses the column/entity helpers of tools/codegen/gen-purchase-order-entities.py. arg: service dir."""
import os, sys
HERE = os.path.dirname(os.path.abspath(__file__))
src = open(os.environ.get("PO_GEN", os.path.join(HERE, "gen-purchase-order-entities.py"))).read()
src = src[:src.index('\nQ = "    "')]
src = src.replace('BASE = sys.argv[1] + "/src/main/java/com/rollingstone/scm/purchaseorder"', 'BASE = sys.argv[1] + "/src/main/java/com/rollingstone/scm/inbound"')
src = src.replace('PKG = "com.rollingstone.scm.purchaseorder"', 'PKG = "com.rollingstone.scm.inbound"')
exec(src)
ASN = '", catalog = "scm_asn_db'   # @Table(name = "x", catalog = "scm_asn_db"): MySQL calls a database a catalog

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

CMD = ["PENDING", "CONFIRMED", "FAILED"]
gen("asn", "AsnHeader", "asn_header" + ASN, """ * An advance shipping notice: what a supplier says it has shipped to one facility, against which purchase orders.
 * Lives in scm_asn_db. Receipts never change it; they add rows to asn_receipt_projection.""",
    [("asn_number", "str:64", "nf"), ("supplier_ref", "str:64", "n"), ("supplier_site_ref", "str:64", "n"), ("destination_facility_ref", "str:64", "n"),
     ("carrier_ref", "str:64", ""), ("shipment_reference", "str:64", "n"), ("status", "enum:Status", "n"), ("revision", "int", "n"),
     ("shipped_at", "instant", ""), ("expected_arrival", "instant", ""), ("transport_mode", "str:64", "n")],
    ["asn_number"], enums={"Status": ["ANNOUNCED", "ARRIVED", "RECEIVING", "RECEIVED", "CLOSED", "CANCELLED"]},
    repo="""        Optional<AsnHeader> findByTenantIdAndAsnNumber(String tenantId, String asnNumber);

        boolean existsByTenantIdAndAsnNumber(String tenantId, String asnNumber);

        long countByTenantIdAndStatus(String tenantId, Status status);

""" + lock("AsnHeader") + search("AsnHeader", " and (:status is null or e.status = :status) and (:supplier is null or e.supplierRef = :supplier)"
        " and (:facility is null or e.destinationFacilityRef = :facility) and (:q is null or lower(e.asnNumber) like :q or lower(e.shipmentReference) like :q)",
        '@Param("status") Status status, @Param("supplier") String supplier, @Param("facility") String facility, @Param("q") String q'))

gen("asn", "AsnOrder", "asn_order" + ASN, " * A purchase order an ASN ships against (its id, number and the revision the supplier shipped to).",
    [("asn_id", "long", "nf"), ("po_ref", "long", "nf"), ("po_number", "str:64", "n"), ("po_revision", "int", "n")],
    ["asn_id", "po_ref", "po_number", "po_revision"], repo="        List<AsnOrder> findByTenantIdAndAsnIdOrderById(String tenantId, Long asnId);\n")

gen("asn", "AsnLine", "asn_line" + ASN, """ * One shipped item of an ASN. po_line_ref / po_schedule_ref hold the purchase order line and schedule NUMBERS.""",
    [("asn_id", "long", "nf"), ("asn_order_id", "long", ""), ("line_number", "int", "nf"), ("po_line_ref", "long", ""), ("po_schedule_ref", "long", ""),
     ("item_ref", "str:64", "n"), ("shipped_qty", "dec", "n"), ("uom_code", "str:64", "n"), ("lot_code", "str:64", ""), ("expiry_date", "date", ""),
     ("origin_country", "char:2", "")],
    ["asn_id", "line_number"], repo="        List<AsnLine> findByTenantIdAndAsnIdOrderByLineNumber(String tenantId, Long asnId);\n")

gen("asn", "AsnHandlingUnit", "asn_handling_unit" + ASN, " * A package of an ASN (pallet, case); parent_id nests cases on pallets. SSCC is unique in the tenant.",
    [("asn_id", "long", "nf"), ("parent_id", "long", ""), ("package_code", "str:64", "n"), ("sscc", "str:18", ""), ("package_type", "str:64", "n"),
     ("gross_weight", "dec", ""), ("weight_uom", "str:64", ""), ("volume", "dec", "")],
    ["asn_id", "package_code"], repo="""        List<AsnHandlingUnit> findByTenantIdAndAsnIdOrderById(String tenantId, Long asnId);

        boolean existsByTenantIdAndSscc(String tenantId, String sscc);

        Optional<AsnHandlingUnit> findByTenantIdAndAsnIdAndPackageCode(String tenantId, Long asnId, String packageCode);
""")

gen("asn", "AsnHuContent", "asn_hu_content" + ASN, " * How much of an ASN line is packed in a handling unit.",
    [("asn_id", "long", "nf"), ("hu_id", "long", "nf"), ("asn_line_id", "long", "nf"), ("quantity", "dec", "n")],
    ["asn_id", "hu_id", "asn_line_id", "quantity"], repo="        List<AsnHuContent> findByTenantIdAndAsnId(String tenantId, Long asnId);\n")

gen("asn", "AsnStatusHistory", "asn_status_history" + ASN, " * Every status change of an ASN (append-only).",
    [("asn_id", "long", "nf"), ("from_status", "str:64", "f"), ("to_status", "str:64", "nf"), ("reason_code", "str:64", "f"), ("changed_at", "instant", "nf")],
    ["asn_id", "from_status", "to_status", "reason_code", "changed_at"], repo="        List<AsnStatusHistory> findByTenantIdAndAsnIdOrderById(String tenantId, Long asnId);\n")

gen("asn", "AsnReceiptProjection", "asn_receipt_projection" + ASN, """ * What receiving reported against an ASN line (append-only). receipt_event_id is the receipt line's command id, so a
 * receipt is counted once; receipt_ref is the inbound receipt id.""",
    [("asn_id", "long", "nf"), ("asn_line_id", "long", "nf"), ("receipt_event_id", "bin:16", "nf"), ("receipt_ref", "long", "nf"),
     ("quantity_delta", "dec", "nf"), ("event_time", "instant", "nf")],
    ["asn_id", "asn_line_id", "receipt_event_id", "receipt_ref", "quantity_delta", "event_time"],
    repo="        List<AsnReceiptProjection> findByTenantIdAndAsnId(String tenantId, Long asnId);\n")

gen("asn", "AsnCancellation", "asn_cancellation" + ASN, " * A cancelled ASN: which revision, why and when (decision ACCEPTED: an ASN is cancelled before anything is received).",
    [("asn_id", "long", "nf"), ("revision", "int", "nf"), ("reason_code", "str:64", "nf"), ("requested_at", "instant", "nf"), ("decision", "str:64", "n"),
     ("decided_at", "instant", "")],
    ["asn_id", "revision", "reason_code", "requested_at", "decision"], repo="        List<AsnCancellation> findByTenantIdAndAsnIdOrderById(String tenantId, Long asnId);\n")

gen("model", "InboundOrderType", "inbound_order_type", """ * A kind of inbound order (STANDARD, ASN_REQUIRED, DIRECT ...) and its receiving rules: whether receipts need an ASN
 * and whether received stock gets putaway tasks. Copied from the platform template into every tenant.""",
    [("code", "str:64", "nf"), ("name", "str:200", "n"), ("requires_asn", "bool", "n"), ("putaway_required", "bool", "n")],
    ["code"], repo="""        Optional<InboundOrderType> findByTenantIdAndCode(String tenantId, String code);

        boolean existsByTenantIdAndCode(String tenantId, String code);

        @Query("select e from InboundOrderType e where e.tenantId = :tenantId and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.code) like :q or lower(e.name) like :q)")
        Page<InboundOrderType> search(@Param("tenantId") String tenantId, @Param("status") GovernedEntity.Lifecycle status,
                                      @Param("q") String q, Pageable pageable);
""")

gen("receiving", "InboundOrder", "inbound_order", """ * What a facility expects to receive: built from an ASN or from a purchase order's open deliveries. source_ref is the
 * ASN or purchase order id, source_number its number.""",
    [("facility_ref", "str:64", "nf"), ("inbound_number", "str:64", "nf"), ("order_type_id", "long", "nf"), ("source_number", "str:64", "nf"),
     ("source_type", "enum:SourceType", "nf"), ("source_ref", "long", "nf"), ("supplier_ref", "str:64", ""), ("asn_ref", "long", ""),
     ("status", "enum:Status", "n"), ("expected_at", "instant", "")],
    ["facility_ref", "inbound_number", "order_type_id", "source_number", "source_type", "source_ref"],
    enums={"SourceType": ["ASN", "PURCHASE_ORDER"], "Status": ["OPEN", "RECEIVING", "RECEIVED", "CLOSED", "CANCELLED"]},
    repo="""        Optional<InboundOrder> findByTenantIdAndInboundNumber(String tenantId, String inboundNumber);

        boolean existsByTenantIdAndInboundNumber(String tenantId, String inboundNumber);

        boolean existsByTenantIdAndSourceTypeAndSourceRefAndStatusNot(String tenantId, SourceType sourceType, Long sourceRef, Status status);

        boolean existsByTenantIdAndSourceTypeAndSourceRefAndStatusIn(String tenantId, SourceType sourceType, Long sourceRef, Collection<Status> statuses);

        List<InboundOrder> findByTenantIdAndSourceTypeAndSourceRefOrderById(String tenantId, SourceType sourceType, Long sourceRef);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndOrderTypeIdAndStatusIn(String tenantId, Long orderTypeId, Collection<Status> statuses);

""" + lock("InboundOrder") + search("InboundOrder", " and (:status is null or e.status = :status) and (:facility is null or e.facilityRef = :facility)"
        " and (:q is null or lower(e.inboundNumber) like :q or lower(e.sourceNumber) like :q)",
        '@Param("status") Status status, @Param("facility") String facility, @Param("q") String q'))

gen("receiving", "InboundOrderLine", "inbound_order_line", """ * One expected item of an inbound order: which purchase order line and delivery it receives against, for which
 * inventory owner, and the over-receipt tolerance the purchase order allows.""",
    [("order_id", "long", "nf"), ("line_number", "int", "nf"), ("item_ref", "str:64", "n"), ("owner_ref", "str:64", "n"), ("po_line_ref", "long", ""),
     ("po_schedule_ref", "long", ""), ("po_number", "str:64", ""), ("asn_line_ref", "long", ""), ("over_receipt_pct", "dec:7,4", "n"),
     ("expected_qty", "dec", "n"), ("received_qty", "dec", "n"), ("uom_code", "str:64", "n"), ("base_units_per_uom", "dec", "n")],
    ["order_id", "line_number"], repo="        List<InboundOrderLine> findByTenantIdAndOrderIdOrderByLineNumber(String tenantId, Long orderId);\n")

gen("receiving", "Receipt", "receipt", """ * One unloading at a dock for an inbound order. Lines are scanned while it is OPEN; confirming it records the stock
 * in inventory and the receipt on the purchase order through the command log (receipt_inventory_command).""",
    [("order_id", "long", "nf"), ("receipt_number", "str:64", "nf"), ("appointment_ref", "long", ""), ("dock_ref", "str:64", ""),
     ("status", "enum:Status", "n"), ("opened_at", "instant", "nf"), ("closed_at", "instant", "")],
    ["order_id", "receipt_number", "opened_at"], enums={"Status": ["OPEN", "CONFIRMED", "CANCELLED"]},
    repo="""        Optional<Receipt> findByTenantIdAndReceiptNumber(String tenantId, String receiptNumber);

        List<Receipt> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        boolean existsByTenantIdAndOrderIdAndStatus(String tenantId, Long orderId, Status status);

        boolean existsByTenantIdAndOrderIdAndStatusNot(String tenantId, Long orderId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);

""" + lock("Receipt") + search("Receipt", " and (:status is null or e.status = :status) and (:q is null or lower(e.receiptNumber) like :q)",
        '@Param("status") Status status, @Param("q") String q'))

gen("receiving", "ReceiptLine", "receipt_line", """ * What was counted for one inbound order line: actual = accepted + rejected. Accepted goes onto stock at the
 * receiving location; rejected (damaged, refused) is reported to the purchase order as damaged.""",
    [("order_id", "long", "nf"), ("receipt_id", "long", "nf"), ("order_line_id", "long", "nf"), ("line_number", "int", "nf"), ("actual_qty", "dec", "n"),
     ("accepted_qty", "dec", "n"), ("rejected_qty", "dec", "n"), ("lot_code", "str:64", ""), ("expires_on", "date", ""),
     ("receiving_location_ref", "str:64", "n"), ("status", "enum:Status", "n")],
    ["order_id", "receipt_id", "order_line_id", "line_number"], enums={"Status": ["OPEN", "CONFIRMED"]},
    repo="""        List<ReceiptLine> findByTenantIdAndReceiptIdOrderByLineNumber(String tenantId, Long receiptId);

        List<ReceiptLine> findByTenantIdAndIdIn(String tenantId, Collection<Long> ids);

        List<ReceiptLine> findByTenantIdAndOrderIdAndStatus(String tenantId, Long orderId, Status status);

        List<ReceiptLine> findByTenantIdAndOrderLineIdOrderById(String tenantId, Long orderLineId);
""")

gen("receiving", "ReceiptHu", "receipt_hu", " * A pallet or case received under its LPN (licence plate); asn_hu_ref links it to the ASN package it came as.",
    [("receipt_id", "long", "nf"), ("lpn", "str:64", "nf"), ("asn_hu_ref", "long", ""), ("inventory_hu_ref", "long", ""), ("status", "str:64", "n")],
    ["receipt_id", "lpn"], repo="""        Optional<ReceiptHu> findByTenantIdAndReceiptIdAndLpn(String tenantId, Long receiptId, String lpn);

        List<ReceiptHu> findByTenantIdAndReceiptIdOrderById(String tenantId, Long receiptId);
""")

gen("receiving", "ReceiptHuContent", "receipt_hu_content", " * How much of a receipt line is on a received unit.",
    [("receipt_id", "long", "nf"), ("hu_id", "long", "nf"), ("receipt_line_id", "long", "nf"), ("quantity", "dec", "n")],
    ["receipt_id", "hu_id", "receipt_line_id", "quantity"], repo="""        List<ReceiptHuContent> findByTenantIdAndReceiptId(String tenantId, Long receiptId);

        List<ReceiptHuContent> findByTenantIdAndReceiptLineId(String tenantId, Long receiptLineId);
""")

gen("receiving", "ReceiptDiscrepancy", "receipt_discrepancy", """ * A difference found at receiving: SHORTAGE (less than expected when the order closed), OVERAGE (more, within the
 * purchase order's tolerance) or DAMAGE (rejected at the dock). A supervisor resolves or waives it.""",
    [("receipt_line_id", "long", "nf"), ("discrepancy_type", "enum:Type", "nf"), ("expected_qty", "dec", "n"), ("actual_qty", "dec", "n"),
     ("status", "enum:Status", "n"), ("resolution_code", "str:64", "")],
    ["receipt_line_id", "discrepancy_type", "expected_qty", "actual_qty"],
    enums={"Type": ["SHORTAGE", "OVERAGE", "DAMAGE"], "Status": ["OPEN", "INVESTIGATING", "RESOLVED", "WAIVED"]},
    repo="""        List<ReceiptDiscrepancy> findByTenantIdAndReceiptLineIdIn(String tenantId, Collection<Long> receiptLineIds);

        long countByTenantIdAndStatus(String tenantId, Status status);

""" + search("ReceiptDiscrepancy", " and (:status is null or e.status = :status)", '@Param("status") Status status'))

gen("receiving", "ReceiptCommand", "receipt_inventory_command", """ * The command log: one row per receipt line and target (INVENTORY_RECEIPT to inventory-service, PO_RECEIPT to
 * purchase-order-service), written in the same transaction as the receipt. command_id is sent as the target's
 * idempotency key, so resending is safe. PENDING rows are sent by ReceiptDispatcher until CONFIRMED; a refusal
 * (4xx) or too many attempts makes them FAILED until a supervisor resends them.""",
    [("receipt_line_id", "long", "nf"), ("command_id", "bin:16", "nf"), ("command_type", "enum:Type", "nf"), ("quantity", "dec", "nf"),
     ("status", "enum:Status", "n"), ("inventory_transaction_ref", "long", ""), ("submitted_at", "instant", "nf"), ("confirmed_at", "instant", ""),
     ("target_reference", "str:64", ""), ("attempts", "int", "n"), ("last_error", "str:1000", ""), ("next_attempt_at", "instant", "")],
    ["receipt_line_id", "command_id", "command_type", "quantity", "submitted_at"],
    enums={"Type": ["INVENTORY_RECEIPT", "PO_RECEIPT"], "Status": CMD},
    repo="""        List<ReceiptCommand> findByTenantIdAndReceiptLineIdIn(String tenantId, Collection<Long> receiptLineIds);

        List<ReceiptCommand> findByTenantIdAndReceiptLineIdInAndStatus(String tenantId, Collection<Long> receiptLineIds, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);

        Page<ReceiptCommand> findByTenantIdAndStatus(String tenantId, Status status, Pageable pageable);

""" + due("ReceiptCommand") + lock("ReceiptCommand"))

gen("receiving", "ReceiptStatusHistory", "receipt_status_history", " * Every status change of a receipt (append-only).",
    [("receipt_id", "long", "nf"), ("from_status", "str:64", "f"), ("to_status", "str:64", "nf"), ("changed_at", "instant", "nf"), ("reason_code", "str:64", "f")],
    ["receipt_id", "from_status", "to_status", "changed_at", "reason_code"],
    repo="        List<ReceiptStatusHistory> findByTenantIdAndReceiptIdOrderById(String tenantId, Long receiptId);\n")

gen("receiving", "PutawayPlan", "putaway_plan", " * The putaway tasks made for one confirmed receipt.",
    [("receipt_id", "long", "nf"), ("plan_number", "str:64", "nf"), ("strategy_ref", "long", ""), ("status", "enum:Status", "n"), ("planned_at", "instant", "nf")],
    ["receipt_id", "plan_number", "planned_at"], enums={"Status": ["OPEN", "COMPLETED", "CANCELLED"]},
    repo="        Optional<PutawayPlan> findByTenantIdAndReceiptId(String tenantId, Long receiptId);\n")

gen("receiving", "PutawayWork", "putaway_work", """ * Move the accepted stock of one receipt line from the receiving location to storage. WAITING_STOCK until inventory
 * confirmed the receipt (balance_ref = the inventory balance to move from), then OPEN; confirmations move it.""",
    [("receipt_id", "long", "nf"), ("plan_id", "long", "nf"), ("receipt_line_id", "long", "nf"), ("hu_id", "long", ""), ("source_location_ref", "str:64", "n"),
     ("destination_location_ref", "str:64", ""), ("planned_qty", "dec", "n"), ("confirmed_qty", "dec", "n"), ("uom_code", "str:64", ""), ("task_ref", "long", ""),
     ("status", "enum:Status", "n"), ("work_number", "str:64", "nf"), ("balance_ref", "long", "")],
    ["receipt_id", "plan_id", "receipt_line_id", "work_number"],
    enums={"Status": ["WAITING_STOCK", "OPEN", "IN_PROGRESS", "COMPLETED", "CANCELLED"]},
    repo="""        Optional<PutawayWork> findByTenantIdAndWorkNumber(String tenantId, String workNumber);

        Optional<PutawayWork> findByTenantIdAndReceiptLineId(String tenantId, Long receiptLineId);

        List<PutawayWork> findByTenantIdAndReceiptIdOrderById(String tenantId, Long receiptId);

        List<PutawayWork> findByTenantIdAndPlanId(String tenantId, Long planId);

        long countByTenantIdAndStatus(String tenantId, Status status);

""" + lock("PutawayWork") + search("PutawayWork", " and (:status is null or e.status = :status) and (:q is null or lower(e.workNumber) like :q)",
        '@Param("status") Status status, @Param("q") String q'))

gen("receiving", "PutawayConfirmation", "putaway_confirmation", """ * One scan at the destination: a quantity of a putaway task moved to a location. Sent to inventory as a confirmed
 * movement with command_id as its idempotency key; retried like receipt commands.""",
    [("work_id", "long", "nf"), ("command_id", "bin:16", "nf"), ("inventory_transaction_ref", "long", ""), ("confirmed_qty", "dec", "nf"),
     ("status", "enum:Status", "n"), ("confirmed_at", "instant", ""), ("destination_location_ref", "str:64", "nf"), ("attempts", "int", "n"),
     ("last_error", "str:1000", ""), ("next_attempt_at", "instant", "")],
    ["work_id", "command_id", "confirmed_qty", "destination_location_ref"], enums={"Status": CMD},
    repo="""        List<PutawayConfirmation> findByTenantIdAndWorkIdOrderById(String tenantId, Long workId);

        long countByTenantIdAndStatus(String tenantId, Status status);

""" + due("PutawayConfirmation") + lock("PutawayConfirmation"))
print("entities written")
