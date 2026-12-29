"""Generates the JPA entities of purchase-order-service from a compact spec (one class per table, GovernedEntity base)."""
import os, sys

BASE = sys.argv[1] + "/src/main/java/com/rollingstone/scm/purchaseorder"
PKG = "com.rollingstone.scm.purchaseorder"


def camel(col):
    p = col.split("_")
    return p[0] + "".join(x.capitalize() for x in p[1:])


def jtype(kind):
    k = kind.split(":")[0]
    return {"str": "String", "char": "String", "dec": "BigDecimal", "long": "Long", "int": "Integer", "date": "LocalDate",
            "instant": "Instant", "bool": "boolean", "bin": "byte[]", "json": "String"}.get(k) or kind.split(":")[1]


def column(col, kind, nn, fix):
    a = [f'name = "{col}"']
    if nn:
        a.append("nullable = false")
    if fix:
        a.append("updatable = false")
    k, _, arg = kind.partition(":")
    if k == "str":
        a.append(f"length = {arg}")
    elif k == "char":
        a.append(f'columnDefinition = "char({arg})"')
    elif k == "dec":
        p, s = (arg or "20,6").split(",")
        a.append(f"precision = {p}, scale = {s}")
    elif k == "bool":
        a.append('columnDefinition = "tinyint unsigned"')
    elif k == "bin":
        a.append(f'columnDefinition = "binary({arg})", length = {arg}')
    elif k == "json":
        a.append('columnDefinition = "json"')
    elif k == "enum":
        a.append("length = 64")
    out = []
    if k == "enum":
        out += ["    @Enumerated(EnumType.STRING)", "    @JdbcTypeCode(SqlTypes.VARCHAR)"]
    out.append(f"    @Column({', '.join(a)})")
    return out


def gen(pkg, name, table, doc, fields, ctor, enums=None, repo="", extra=""):
    """fields: (column, kind, flags) flags: n = NOT NULL, f = fixed (not updatable)."""
    enums = enums or {}
    imports = {f"{PKG}.model.GovernedEntity", f"{PKG}.model.GovernedRepository", "jakarta.persistence.Column",
               "jakarta.persistence.Entity", "jakarta.persistence.Table"}
    body = []
    for en, vals in enums.items():
        body.append(f"    public enum {en} {{ {', '.join(vals)} }}\n")
    for col, kind, flags in fields:
        t = jtype(kind)
        body += column(col, kind, "n" in flags, "f" in flags)
        body.append(f"    private {t} {camel(col)};\n")
        if t == "BigDecimal": imports.add("java.math.BigDecimal")
        if t == "LocalDate": imports.add("java.time.LocalDate")
        if t == "Instant": imports.add("java.time.Instant")
        if kind.startswith("enum"):
            imports |= {"jakarta.persistence.EnumType", "jakarta.persistence.Enumerated", "org.hibernate.annotations.JdbcTypeCode",
                        "org.hibernate.type.SqlTypes"}
    body.append(f"    protected {name}() {{\n    }}\n")
    params = ", ".join(f"{jtype(k)} {camel(c)}" for c, k, _ in fields if c in ctor)
    assigns = "".join(f"        this.{camel(c)} = {camel(c)};\n" for c, k, _ in fields if c in ctor)
    body.append(f"    public {name}(String tenantId{', ' + params if params else ''}) {{\n        super(tenantId);\n{assigns}    }}\n")
    acc = []
    for col, kind, flags in fields:
        t, n = jtype(kind), camel(col)
        g = ("is" if t == "boolean" else "get") + n[0].upper() + n[1:]
        acc.append(f"    public {t} {g}() {{ return {n}; }}")
        if "f" not in flags:
            acc.append(f"    public void set{n[0].upper() + n[1:]}({t} {n}) {{ this.{n} = {n}; }}")
    body.append("\n".join(acc) + "\n")
    if extra:
        body.append(extra)
    for imp in ("java.util.List", "java.util.Optional", "org.springframework.data.domain.Page", "org.springframework.data.domain.Pageable",
                "org.springframework.data.jpa.repository.Query", "org.springframework.data.repository.query.Param", "java.util.Collection"):
        short = imp.rsplit(".", 1)[1]
        if short + "<" in repo + extra or "@" + short + "(" in repo + extra or short + " " in repo:
            imports.add(imp)
    body.append(f"    public interface Repository extends GovernedRepository<{name}> {{\n{repo}    }}\n")
    jimp = sorted(i for i in imports if i.startswith("java."))
    jakarta = sorted(i for i in imports if i.startswith("jakarta."))
    other = sorted(i for i in imports if not i.startswith(("java.", "jakarta.", PKG)))
    own = sorted(i for i in imports if i.startswith(PKG) and i.rsplit(".", 1)[0] != f"{PKG}.{pkg}")
    head = f"package {PKG}.{pkg};\n\n"
    for group in (jimp, jakarta, other, own):
        if group:
            head += "".join(f"import {i};\n" for i in group) + "\n"
    src = head + f"/**\n{doc}\n */\n@Entity\n@Table(name = \"{table}\")\npublic class {name} extends GovernedEntity {{\n\n" + "\n".join(body) + "}\n"
    d = os.path.join(BASE, pkg)
    os.makedirs(d, exist_ok=True)
    open(os.path.join(d, name + ".java"), "w").write(src)
    return name


Q = "    "
made = []
made.append(gen("model", "PurchaseOrderType", "purchase_order_type", """ * A kind of purchase order (STANDARD, REPLENISHMENT, SPOT, SAMPLE ...) and the rules orders of that kind follow:
 * whether they need approval, above which grand total a second approval by a procurement manager is needed, and how
 * far receipts may differ from the ordered quantity. Copied from the platform template into every tenant.""",
    [("code", "str:64", "nf"), ("name", "str:200", "n"), ("requires_approval", "bool", "n"), ("allow_over_receipt", "bool", "n"),
     ("approval_threshold", "dec", ""), ("over_receipt_pct", "dec:7,4", "n"), ("under_receipt_pct", "dec:7,4", "n")],
    ["code"], repo=Q + """    Optional<PurchaseOrderType> findByTenantIdAndCode(String tenantId, String code);

        boolean existsByTenantIdAndCode(String tenantId, String code);

        @Query("select e from PurchaseOrderType e where e.tenantId = :tenantId and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.code) like :q or lower(e.name) like :q)")
        Page<PurchaseOrderType> search(@Param("tenantId") String tenantId, @Param("status") GovernedEntity.Lifecycle status,
                                       @Param("q") String q, Pageable pageable);
""".replace("\n    ", "\n    ", 1)))

made.append(gen("order", "PurchaseOrder", "purchase_order", """ * A purchase order: what the tenant buys from one supplier site, for which organization and legal entity, in one
 * currency. Its status moves only through order commands (submit, approve, issue, acknowledge, receive, close, cancel);
 * every change is in po_status_history. Totals are computed from the lines and charges, never sent by clients:
 * grand total = subtotal + tax + charges - discounts.""",
    [("po_number", "str:64", "nf"), ("order_type_id", "long", "n"), ("organization_ref", "str:64", "n"), ("legal_entity_ref", "str:64", "n"),
     ("supplier_ref", "str:64", "n"), ("supplier_site_ref", "str:64", "n"), ("buyer_subject", "str:200", "n"), ("currency_code", "char:3", "n"),
     ("payment_term_code", "str:64", ""), ("incoterm_code", "str:64", ""), ("order_date", "date", "n"), ("status", "enum:Status", "n"),
     ("submitted_by", "str:255", ""), ("revision_number", "int", "n"), ("subtotal", "dec", "n"), ("tax_total", "dec", "n"),
     ("charge_total", "dec", "n"), ("discount_total", "dec", "n"), ("grand_total", "dec", "n")],
    ["po_number"], enums={"Status": ["DRAFT", "PENDING_APPROVAL", "APPROVED", "ISSUED", "ACKNOWLEDGED", "PARTIALLY_RECEIVED", "RECEIVED",
                                     "CLOSED", "CANCELLED"]},
    repo="""        Optional<PurchaseOrder> findByTenantIdAndPoNumber(String tenantId, String poNumber);

        /** Locks the order row for the rest of the transaction (SELECT ... FOR UPDATE). */
        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select p from PurchaseOrder p where p.id = :id")
        PurchaseOrder lockById(@Param("id") Long id);

        boolean existsByTenantIdAndPoNumber(String tenantId, String poNumber);

        /** {@code q} matches the order number, the supplier, or an item code or supplier SKU on one of the order's lines. */
        @Query(\"\"\"
                select p from PurchaseOrder p where p.tenantId = :tenantId and (:status is null or p.status = :status)
                  and (:supplier is null or p.supplierRef = :supplier) and (:buyer is null or lower(p.buyerSubject) like :buyer)
                  and (:item is null or exists (select 1 from PurchaseOrderLine i where i.tenantId = p.tenantId and i.poId = p.id
                       and i.itemRef = :item))
                  and (:q is null or lower(p.poNumber) like :q or lower(p.supplierRef) like :q
                       or exists (select 1 from PurchaseOrderLine l where l.tenantId = p.tenantId and l.poId = p.id
                                  and (lower(l.itemRef) like :q or lower(l.supplierItemRef) like :q)))
                order by p.id desc\"\"\")
        Page<PurchaseOrder> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("supplier") String supplier,
                                   @Param("buyer") String buyer, @Param("item") String item, @Param("q") String q, Pageable pageable);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndOrderTypeIdAndStatusIn(String tenantId, Long orderTypeId, Collection<Status> statuses);

        List<PurchaseOrder> findByTenantIdAndStatusIn(String tenantId, Collection<Status> statuses);
"""))

made.append(gen("order", "PurchaseOrderAddress", "purchase_order_address", """ * An address printed on the order: where the supplier ships from, where to invoice, where to deliver.""",
    [("po_id", "long", "nf"), ("address_role", "enum:Role", "n"), ("address_code", "str:64", "n"), ("party_name", "str:200", "n"),
     ("line1", "str:200", "n"), ("line2", "str:200", ""), ("city", "str:200", "n"), ("subdivision", "str:64", ""),
     ("postal_code", "str:64", ""), ("country_code", "char:2", "n")],
    ["po_id"], enums={"Role": ["SHIP_FROM", "BILL_TO", "SHIP_TO"]},
    repo="""        List<PurchaseOrderAddress> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);
"""))

made.append(gen("order", "PurchaseOrderLine", "purchase_order_line", """ * One item on an order: quantity in the purchase unit ({@code uomCode}, holding {@code baseUnitsPerUom} base units),
 * price, discount and tax. {@code receivedQty} and {@code cancelledQty} move only through receipts and approved
 * cancellations; the tolerances come from the order type when the line is created.""",
    [("po_id", "long", "nf"), ("line_number", "int", "nf"), ("item_ref", "str:64", "n"), ("supplier_item_ref", "str:128", ""),
     ("item_description", "str:200", "n"), ("ordered_qty", "dec", "n"), ("cancelled_qty", "dec", "n"), ("received_qty", "dec", "n"),
     ("uom_code", "str:64", "n"), ("unit_price", "dec", "n"), ("base_units_per_uom", "dec", "n"), ("contract_unit_price", "dec", ""),
     ("discount_amount", "dec", "n"), ("tax_amount", "dec", "n"), ("line_total", "dec", "n"), ("status", "enum:Status", "n"),
     ("over_receipt_pct", "dec:7,4", "n"), ("under_receipt_pct", "dec:7,4", "n")],
    ["po_id", "line_number"], enums={"Status": ["OPEN", "PARTIAL", "RECEIVED", "CANCELLED", "CLOSED"]},
    extra="""    /** Ordered minus cancelled: what the supplier still owes in total. */
    public BigDecimal netOrdered() { return orderedQty.subtract(cancelledQty); }

    /** What is still to come: net ordered minus received (never below zero). */
    public BigDecimal openQty() { return netOrdered().subtract(receivedQty).max(BigDecimal.ZERO); }
""",
    repo="""        List<PurchaseOrderLine> findByTenantIdAndPoIdOrderByLineNumber(String tenantId, Long poId);

        Optional<PurchaseOrderLine> findByTenantIdAndPoIdAndLineNumber(String tenantId, Long poId, Integer lineNumber);
"""))

made.append(gen("order", "DeliverySchedule", "po_delivery_schedule", """ * When and where (facility) part of a line is to be delivered. Receiving reports against a schedule; the
 * supplier's acknowledgment may confirm a delivery date.""",
    [("po_id", "long", "nf"), ("po_line_id", "long", "nf"), ("schedule_number", "int", "nf"), ("destination_facility_ref", "str:64", "n"),
     ("ship_to_address_id", "long", ""), ("scheduled_qty", "dec", "n"), ("cancelled_qty", "dec", "n"), ("received_qty", "dec", "n"),
     ("requested_ship_date", "date", ""), ("requested_delivery_date", "date", "n"), ("confirmed_delivery_date", "date", ""),
     ("status", "enum:Status", "n")],
    ["po_id", "po_line_id", "schedule_number"], enums={"Status": ["OPEN", "PARTIAL", "COMPLETE", "CANCELLED"]},
    extra="""    public BigDecimal openQty() { return scheduledQty.subtract(cancelledQty).subtract(receivedQty).max(BigDecimal.ZERO); }

    /** What is still to arrive of one item in one unit of measure. */
    public record OpenTotal(String itemCode, String uomCode, Long deliveries, BigDecimal openQty, BigDecimal openBaseQty,
                            LocalDate firstDueDate, LocalDate lastDueDate) { }

    /** One delivery of the item an order search asks for. */
    public record ItemDelivery(Long poId, Integer lineNumber, String facilityCode, LocalDate dueDate, String uomCode, BigDecimal orderedQty,
                               BigDecimal openQty, BigDecimal baseUnitsPerUom) { }

    /** Sums of one item over the orders of a search, per order status, facility and unit. */
    public record ItemSum(PurchaseOrder.Status status, String facilityCode, String uomCode, Long deliveries, BigDecimal orderedQty,
                          BigDecimal orderedBaseQty, BigDecimal openQty, BigDecimal openBaseQty) { }
""",
    repo="""        List<DeliverySchedule> findByTenantIdAndPoIdOrderByPoLineIdAscScheduleNumberAsc(String tenantId, Long poId);

        List<DeliverySchedule> findByTenantIdAndPoLineIdOrderByScheduleNumber(String tenantId, Long poLineId);

        /** Open deliveries of orders the supplier has (issued, acknowledged, partly received): what receiving should expect. */
        @Query(\"\"\"
                select s from DeliverySchedule s, PurchaseOrder p where s.tenantId = :tenantId and p.id = s.poId
                  and p.status in :statuses and s.status in :open
                  and (:facility is null or s.destinationFacilityRef = :facility)
                  and (:item is null or exists (select 1 from PurchaseOrderLine l where l.id = s.poLineId and l.itemRef = :item))
                  and (:from is null or coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate) >= :from)
                  and (:to is null or coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate) <= :to)
                order by coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate), s.poId, s.poLineId, s.scheduleNumber\"\"\")
        Page<DeliverySchedule> expected(@Param("tenantId") String tenantId, @Param("statuses") Collection<PurchaseOrder.Status> statuses,
                                        @Param("open") Collection<Status> open, @Param("facility") String facility,
                                        @Param("item") String item, @Param("from") LocalDate from, @Param("to") LocalDate to,
                                        Pageable pageable);

        /** The sums of {@link #expected} per item and unit, over every matching delivery (not one page of them). */
        @Query(\"\"\"
                select new com.rollingstone.scm.purchaseorder.order.DeliverySchedule$OpenTotal(l.itemRef, l.uomCode, count(s),
                       sum(s.scheduledQty - s.cancelledQty - s.receivedQty),
                       sum((s.scheduledQty - s.cancelledQty - s.receivedQty) * l.baseUnitsPerUom),
                       min(coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate)), max(coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate)))
                from DeliverySchedule s, PurchaseOrder p, PurchaseOrderLine l
                where s.tenantId = :tenantId and p.id = s.poId and l.id = s.poLineId
                  and p.status in :statuses and s.status in :open and l.itemRef in :items
                  and s.scheduledQty - s.cancelledQty - s.receivedQty > 0
                  and (:facility is null or s.destinationFacilityRef = :facility)
                  and (:from is null or coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate) >= :from)
                  and (:to is null or coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate) <= :to)
                group by l.itemRef, l.uomCode order by l.itemRef, l.uomCode\"\"\")
        List<OpenTotal> expectedTotals(@Param("tenantId") String tenantId, @Param("statuses") Collection<PurchaseOrder.Status> statuses,
                                       @Param("open") Collection<Status> open, @Param("items") Collection<String> items,
                                       @Param("facility") String facility, @Param("from") LocalDate from, @Param("to") LocalDate to);

        /** The deliveries of {@code item} on the given orders; the open quantity is 0 once nothing more is to come. */
        @Query(\"\"\"
                select new com.rollingstone.scm.purchaseorder.order.DeliverySchedule$ItemDelivery(s.poId, l.lineNumber, s.destinationFacilityRef,
                       coalesce(s.confirmedDeliveryDate, s.requestedDeliveryDate), l.uomCode, s.scheduledQty - s.cancelledQty,
                       case when p.status in :undelivered and s.status in :open and s.scheduledQty - s.cancelledQty - s.receivedQty > 0
                       then s.scheduledQty - s.cancelledQty - s.receivedQty else 0 end,
                       l.baseUnitsPerUom)
                from DeliverySchedule s, PurchaseOrder p, PurchaseOrderLine l
                where s.tenantId = :tenantId and p.id = s.poId and l.id = s.poLineId and s.poId in :poIds and l.itemRef = :item
                order by s.poId desc, l.lineNumber, s.scheduleNumber\"\"\")
        List<ItemDelivery> itemDeliveries(@Param("tenantId") String tenantId, @Param("poIds") Collection<Long> poIds, @Param("item") String item,
                                          @Param("undelivered") Collection<PurchaseOrder.Status> undelivered, @Param("open") Collection<Status> open);

        /** The item's quantities over every order that matches the filters of PurchaseOrder.Repository.search (not one page of them). */
        @Query(\"\"\"
                select new com.rollingstone.scm.purchaseorder.order.DeliverySchedule$ItemSum(p.status, s.destinationFacilityRef, l.uomCode, count(s),
                       sum(s.scheduledQty - s.cancelledQty), sum((s.scheduledQty - s.cancelledQty) * l.baseUnitsPerUom),
                       sum(case when p.status in :undelivered and s.status in :open and s.scheduledQty - s.cancelledQty - s.receivedQty > 0
                       then s.scheduledQty - s.cancelledQty - s.receivedQty else 0 end),
                       sum(case when p.status in :undelivered and s.status in :open and s.scheduledQty - s.cancelledQty - s.receivedQty > 0
                       then (s.scheduledQty - s.cancelledQty - s.receivedQty) * l.baseUnitsPerUom else 0 end))
                from DeliverySchedule s, PurchaseOrder p, PurchaseOrderLine l
                where s.tenantId = :tenantId and p.id = s.poId and l.id = s.poLineId and l.itemRef = :item
                  and (:status is null or p.status = :status)
                  and (:supplier is null or p.supplierRef = :supplier) and (:buyer is null or lower(p.buyerSubject) like :buyer)
                  and (:q is null or lower(p.poNumber) like :q or lower(p.supplierRef) like :q
                       or exists (select 1 from PurchaseOrderLine x where x.tenantId = p.tenantId and x.poId = p.id
                                  and (lower(x.itemRef) like :q or lower(x.supplierItemRef) like :q)))
                group by p.status, s.destinationFacilityRef, l.uomCode order by p.status, s.destinationFacilityRef, l.uomCode\"\"\")
        List<ItemSum> itemSums(@Param("tenantId") String tenantId, @Param("item") String item, @Param("status") PurchaseOrder.Status status,
                               @Param("supplier") String supplier, @Param("buyer") String buyer, @Param("q") String q,
                               @Param("undelivered") Collection<PurchaseOrder.Status> undelivered, @Param("open") Collection<Status> open);
"""))

made.append(gen("order", "PoCharge", "po_charge", """ * A charge on the order or on one line (freight, handling, duty ...), added to the grand total.""",
    [("po_id", "long", "nf"), ("po_line_id", "long", ""), ("charge_code", "str:64", "n"), ("charge_type", "enum:Type", "n"),
     ("amount", "dec", "n")],
    ["po_id"], enums={"Type": ["FREIGHT", "HANDLING", "DUTY", "OTHER"]},
    repo="""        List<PoCharge> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);
"""))

made.append(gen("order", "PoTaxDetail", "po_tax_detail", """ * A tax on a line: rate times the taxable amount (quantity x price - discount), per tax code and jurisdiction.""",
    [("po_id", "long", "nf"), ("po_line_id", "long", "nf"), ("tax_code", "str:64", "n"), ("jurisdiction_code", "str:64", "n"),
     ("taxable_amount", "dec", "n"), ("tax_rate", "dec:9,6", "n"), ("tax_amount", "dec", "n")],
    ["po_id", "po_line_id"],
    repo="""        List<PoTaxDetail> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);
"""))

made.append(gen("order", "PoApproval", "po_approval", """ * One approval stage of one revision: stage 1 by an approver who is neither the buyer nor the submitter; stage 2,
 * when the grand total is above the order type's threshold, by a procurement manager other than the stage 1 approver.""",
    [("po_id", "long", "nf"), ("revision_number", "int", "nf"), ("stage_number", "int", "nf"), ("approver_subject", "str:200", ""),
     ("decision", "enum:Decision", "n"), ("decided_at", "instant", ""), ("comments", "str:1000", "")],
    ["po_id", "revision_number", "stage_number"], enums={"Decision": ["PENDING", "APPROVED", "REJECTED"]},
    repo="""        List<PoApproval> findByTenantIdAndPoIdOrderByRevisionNumberAscStageNumberAsc(String tenantId, Long poId);

        List<PoApproval> findByTenantIdAndPoIdAndRevisionNumberOrderByStageNumber(String tenantId, Long poId, Integer revisionNumber);
"""))

made.append(gen("order", "PoRevision", "po_revision", """ * What the supplier received at an issue: the whole order as JSON and its SHA-256. Append-only (V3 triggers).""",
    [("po_id", "long", "nf"), ("revision_number", "int", "nf"), ("revision_reason", "str:64", "nf"), ("changed_by_subject", "str:200", "nf"),
     ("issued_at", "instant", "f"), ("snapshot_json", "json", "nf"), ("snapshot_sha256", "bin:32", "nf")],
    ["po_id", "revision_number", "revision_reason", "changed_by_subject", "issued_at", "snapshot_json", "snapshot_sha256"],
    repo="""        List<PoRevision> findByTenantIdAndPoIdOrderByRevisionNumber(String tenantId, Long poId);

        Optional<PoRevision> findByTenantIdAndPoIdAndRevisionNumber(String tenantId, Long poId, Integer revisionNumber);
"""))

made.append(gen("order", "PoStatusHistory", "po_status_history", """ * One status change of an order: from, to, when, who and why. Append-only (V3 triggers).""",
    [("po_id", "long", "nf"), ("previous_status", "str:64", "f"), ("new_status", "str:64", "nf"), ("changed_at", "instant", "nf"),
     ("actor_subject", "str:200", "nf"), ("reason_code", "str:64", "f")],
    ["po_id", "previous_status", "new_status", "changed_at", "actor_subject", "reason_code"],
    repo="""        List<PoStatusHistory> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);
"""))

made.append(gen("order", "PoAcknowledgment", "po_acknowledgment", """ * The supplier's answer to an issued revision: accepted, partly accepted, rejected, or a proposed change.""",
    [("po_id", "long", "nf"), ("revision_number", "int", "nf"), ("ack_reference", "str:64", "nf"), ("ack_status", "enum:Status", "nf"),
     ("received_at", "instant", "nf"), ("source_system", "str:64", "nf")],
    ["po_id", "revision_number", "ack_reference", "ack_status", "received_at", "source_system"],
    enums={"Status": ["ACCEPTED", "REJECTED", "CHANGE_PROPOSED", "PARTIAL"]},
    repo="""        List<PoAcknowledgment> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);

        boolean existsByTenantIdAndPoIdAndSourceSystemAndAckReference(String tenantId, Long poId, String sourceSystem, String ackReference);
"""))

made.append(gen("order", "PoAcknowledgmentLine", "po_acknowledgment_line", """ * The supplier's answer for one line: accepted and rejected quantity, and a price or delivery date it proposes.""",
    [("po_id", "long", "nf"), ("ack_id", "long", "nf"), ("po_line_id", "long", "nf"), ("accepted_qty", "dec", "nf"),
     ("rejected_qty", "dec", "nf"), ("proposed_unit_price", "dec", "f"), ("proposed_delivery_date", "date", "f"), ("reason_code", "str:64", "f")],
    ["po_id", "ack_id", "po_line_id", "accepted_qty", "rejected_qty", "proposed_unit_price", "proposed_delivery_date", "reason_code"],
    repo="""        List<PoAcknowledgmentLine> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);
"""))

made.append(gen("order", "PoCancellation", "po_cancellation", """ * A request to cancel part of a line. A procurement manager other than the requester approves it, which applies it
 * at once (status APPLIED: the line's and schedules' cancelled quantity grow), or rejects it.""",
    [("po_id", "long", "nf"), ("po_line_id", "long", "nf"), ("request_number", "str:64", "nf"), ("requested_qty", "dec", "nf"),
     ("approved_qty", "dec", ""), ("reason_code", "str:64", "nf"), ("status", "enum:Status", "n"), ("requested_at", "instant", "nf"),
     ("applied_at", "instant", "")],
    ["po_id", "po_line_id", "request_number", "requested_qty", "reason_code", "requested_at"],
    enums={"Status": ["REQUESTED", "APPROVED", "REJECTED", "APPLIED"]},
    repo="""        List<PoCancellation> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);

        Optional<PoCancellation> findByTenantIdAndRequestNumber(String tenantId, String requestNumber);

        List<PoCancellation> findByTenantIdAndPoLineIdAndStatus(String tenantId, Long poLineId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @Query("select c from PoCancellation c where c.tenantId = :tenantId and (:status is null or c.status = :status) order by c.id desc")
        Page<PoCancellation> search(@Param("tenantId") String tenantId, @Param("status") Status status, Pageable pageable);
"""))

made.append(gen("order", "PoReceiptEvent", "po_receipt_event", """ * A receipt, reversal or return reported by receiving against a delivery schedule, in the line's purchase unit.
 * ({@code sourceEventId}, {@code receiptLineRef}) is unique: the same report twice is recognised and not counted again.
 * Append-only (V3 triggers).""",
    [("po_id", "long", "nf"), ("po_line_id", "long", "nf"), ("schedule_id", "long", "nf"), ("source_event_id", "bin:16", "nf"),
     ("receipt_line_ref", "str:64", "nf"), ("movement_type", "enum:Movement", "nf"), ("quantity", "dec", "nf"), ("uom_code", "str:64", "nf"),
     ("occurred_at", "instant", "nf")],
    ["po_id", "po_line_id", "schedule_id", "source_event_id", "receipt_line_ref", "movement_type", "quantity", "uom_code", "occurred_at"],
    enums={"Movement": ["RECEIPT", "REVERSAL", "RETURN"]},
    repo="""        List<PoReceiptEvent> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);

        Optional<PoReceiptEvent> findByTenantIdAndSourceEventIdAndReceiptLineRef(String tenantId, byte[] sourceEventId, String receiptLineRef);

        List<PoReceiptEvent> findByTenantIdAndPoLineIdOrderByIdDesc(String tenantId, Long poLineId);
"""))

made.append(gen("order", "PoReceiptDiscrepancy", "po_receipt_discrepancy", """ * A difference between what was ordered and what arrived (over the tolerance, short at closing, damaged, wrong
 * item), for the buyer to investigate and resolve or waive.""",
    [("po_id", "long", "nf"), ("po_line_id", "long", "nf"), ("receipt_event_id", "long", "nf"), ("discrepancy_type", "enum:Type", "nf"),
     ("quantity", "dec", "nf"), ("resolution_status", "enum:Resolution", "n"), ("resolution_note", "str:1000", "")],
    ["po_id", "po_line_id", "receipt_event_id", "discrepancy_type", "quantity"],
    enums={"Type": ["OVERAGE", "SHORTAGE", "DAMAGE", "WRONG_ITEM"], "Resolution": ["OPEN", "INVESTIGATING", "RESOLVED", "WAIVED"]},
    repo="""        List<PoReceiptDiscrepancy> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);

        long countByTenantIdAndResolutionStatusIn(String tenantId, Collection<Resolution> statuses);

        @Query(\"\"\"
                select d from PoReceiptDiscrepancy d where d.tenantId = :tenantId and (:status is null or d.resolutionStatus = :status)
                order by d.id desc\"\"\")
        Page<PoReceiptDiscrepancy> search(@Param("tenantId") String tenantId, @Param("status") Resolution status, Pageable pageable);
"""))

made.append(gen("order", "PoHold", "po_hold", """ * A hold on an order (quality, finance, supplier, compliance ...): while one is active the order is not approved,
 * issued, changed or received.""",
    [("po_id", "long", "nf"), ("hold_type", "str:64", "nf"), ("reason_code", "str:64", "nf"), ("placed_at", "instant", "nf"),
     ("released_at", "instant", ""), ("released_by", "str:200", "")],
    ["po_id", "hold_type", "reason_code", "placed_at"],
    extra="""    public boolean active() { return releasedAt == null; }
""",
    repo="""        List<PoHold> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);

        long countByTenantIdAndPoIdAndReleasedAtIsNull(String tenantId, Long poId);

        long countByTenantIdAndReleasedAtIsNull(String tenantId);
"""))
print(len(made), "entities:", ", ".join(made))
