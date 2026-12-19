package com.rollingstone.scm.inbound.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.inbound.asn.AsnHeader;
import com.rollingstone.scm.inbound.asn.AsnLine;
import com.rollingstone.scm.inbound.asn.AsnOrder;
import com.rollingstone.scm.inbound.asn.AsnReceiptProjection;
import com.rollingstone.scm.inbound.change.BusinessAudit;
import com.rollingstone.scm.inbound.common.error.ApiException;
import com.rollingstone.scm.inbound.common.security.Permission;
import com.rollingstone.scm.inbound.engine.InboundRequests.InboundOrderBody;
import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.InboundOrderType;
import com.rollingstone.scm.inbound.receiving.InboundOrder;
import com.rollingstone.scm.inbound.receiving.InboundOrderLine;
import com.rollingstone.scm.inbound.receiving.Receipt;
import com.rollingstone.scm.inbound.receiving.ReceiptDiscrepancy;
import com.rollingstone.scm.inbound.receiving.ReceiptLine;
import com.rollingstone.scm.inbound.remote.RemoteServices;
import com.rollingstone.scm.inbound.tenant.TenantContext;

/**
 * Inbound orders: what a facility expects. Built from an ASN (its lines, less what was already received against it)
 * or straight from a purchase order's open deliveries to one facility. The inventory owner of every line is the
 * order's legal entity; the over-receipt tolerance is copied from the order line.
 *
 * <p>OPEN -> RECEIVING (first confirmed receipt) -> RECEIVED (every line has arrived) -> CLOSED; a supervisor closes
 * early (short, with a comment: SHORTAGE discrepancies) or cancels an order nothing was received against.
 */
@Service
public class InboundOrderService {

    static final Set<InboundOrder.Status> ACTIVE = Set.of(InboundOrder.Status.OPEN, InboundOrder.Status.RECEIVING);
    static final Set<AsnHeader.Status> ASN_RECEIVABLE = Set.of(AsnHeader.Status.ANNOUNCED, AsnHeader.Status.ARRIVED, AsnHeader.Status.RECEIVING);

    private final CommandRunner runner;
    private final TenantContext tenants;
    private final RemoteServices remote;
    private final Numbers numbers;
    private final InboundJournal journal;
    private final AsnService asnService;
    private final InboundOrderType.Repository types;
    private final InboundOrder.Repository orders;
    private final InboundOrderLine.Repository lines;
    private final AsnHeader.Repository asns;
    private final AsnLine.Repository asnLines;
    private final AsnOrder.Repository asnOrders;
    private final AsnReceiptProjection.Repository projections;
    private final Receipt.Repository receipts;
    private final ReceiptLine.Repository receiptLines;
    private final ReceiptDiscrepancy.Repository discrepancies;

    public InboundOrderService(CommandRunner runner, TenantContext tenants, RemoteServices remote, Numbers numbers, InboundJournal journal,
                               AsnService asnService, InboundOrderType.Repository types, InboundOrder.Repository orders,
                               InboundOrderLine.Repository lines, AsnHeader.Repository asns, AsnLine.Repository asnLines,
                               AsnOrder.Repository asnOrders, AsnReceiptProjection.Repository projections, Receipt.Repository receipts,
                               ReceiptLine.Repository receiptLines, ReceiptDiscrepancy.Repository discrepancies) {
        this.runner = runner;
        this.tenants = tenants;
        this.remote = remote;
        this.numbers = numbers;
        this.journal = journal;
        this.asnService = asnService;
        this.types = types;
        this.orders = orders;
        this.lines = lines;
        this.asns = asns;
        this.asnLines = asnLines;
        this.asnOrders = asnOrders;
        this.projections = projections;
        this.receipts = receipts;
        this.receiptLines = receiptLines;
        this.discrepancies = discrepancies;
    }

    /** A line to create. */
    record Planned(String itemCode, String ownerCode, Integer poLine, Integer poSchedule, String poNumber, Long asnLineId,
                   BigDecimal overPct, BigDecimal expected, String uom, BigDecimal baseUnits) {
    }

    record Plan(InboundOrderType type, InboundOrder.SourceType source, long sourceId, String sourceNumber, String facility, String supplier,
                Long asnId, java.time.Instant expectedAt, List<Planned> lines) {
    }

    public CommandRunner.Result create(String tenant, InboundOrderBody b, String key, String source) {
        String tenantId = tenants.operate(tenant, Permission.RECEIVE).tenantId();
        Plan plan = plan(tenantId, b);
        return runner.run(tenant, Permission.RECEIVE, "inbound.create", key, source, plan.sourceNumber(), b, ctx -> {
            String number = b.inboundNumber() != null ? b.inboundNumber() : numbers.next("IB");
            if (orders.existsByTenantIdAndInboundNumber(ctx.tenantId(), number)) {
                throw new ApiException.Conflict("INBOUND_NUMBER_EXISTS", "Inbound order " + number + " already exists");
            }
            if (orders.existsByTenantIdAndSourceTypeAndSourceRefAndStatusIn(ctx.tenantId(), plan.source(), plan.sourceId(), ACTIVE)) {
                throw new ApiException.Conflict(plan.source() == InboundOrder.SourceType.ASN ? "ASN_ALREADY_PLANNED" : "PO_ALREADY_PLANNED",
                        plan.sourceNumber() + " already has an open inbound order; receive against it");
            }
            InboundOrder o = new InboundOrder(ctx.tenantId(), plan.facility(), number, plan.type().getId(), plan.sourceNumber(), plan.source(), plan.sourceId());
            o.setSupplierRef(plan.supplier());
            o.setAsnRef(plan.asnId());
            o.setStatus(InboundOrder.Status.OPEN);
            o.setExpectedAt(b.expectedAt() != null ? b.expectedAt() : plan.expectedAt());
            o.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            int n = 1;
            List<Map<String, Object>> data = new ArrayList<>();
            for (Planned p : plan.lines()) {
                InboundOrderLine l = new InboundOrderLine(ctx.tenantId(), o.getId(), n++);
                l.setItemRef(p.itemCode());
                l.setOwnerRef(p.ownerCode());
                l.setPoLineRef(p.poLine() == null ? null : p.poLine().longValue());
                l.setPoScheduleRef(p.poSchedule() == null ? null : p.poSchedule().longValue());
                l.setPoNumber(p.poNumber());
                l.setAsnLineRef(p.asnLineId());
                l.setOverReceiptPct(p.overPct());
                l.setExpectedQty(p.expected());
                l.setReceivedQty(BigDecimal.ZERO);
                l.setUomCode(p.uom());
                l.setBaseUnitsPerUom(p.baseUnits());
                l.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                lines.save(l);
                data.add(Map.of("lineNumber", l.getLineNumber(), "itemCode", p.itemCode(), "expectedQty", p.expected().toPlainString(), "uomCode", p.uom(),
                        "poNumber", p.poNumber(), "poLineNumber", p.poLine()));
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("inboundNumber", number);
            d.put("orderTypeCode", plan.type().getCode());
            d.put("facilityCode", plan.facility());
            d.put("sourceType", plan.source().name());
            d.put("sourceNumber", plan.sourceNumber());
            d.put("lines", data);
            journal.event(ctx.tenantId(), "InboundOrder", o.getId(), o.version(), number, "InboundOrderCreated", BusinessAudit.Operation.CREATE,
                    "inbound-order.create", o.getStatus().name(), null, d);
            return o.getId();
        });
    }

    /** Reads what the order needs from the ASN or the purchase order (before the transaction). */
    Plan plan(String tenantId, InboundOrderBody b) {
        if ((b.asnNumber() == null) == (b.poNumber() == null)) {
            throw new ApiException.BusinessRule("SOURCE_REQUIRED", "Give exactly one of asnNumber or poNumber");
        }
        String typeCode = b.orderTypeCode() == null ? "STANDARD" : b.orderTypeCode();
        InboundOrderType type = types.findByTenantIdAndCode(tenantId, typeCode)
                .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_ORDER_TYPE", "orderTypeCode: there is no inbound order type " + typeCode));
        if (!type.isActive()) {
            throw new ApiException.BusinessRule("ORDER_TYPE_NOT_ACTIVE", "orderTypeCode: " + typeCode + " is " + type.getLifecycleStatus());
        }
        return b.asnNumber() != null ? fromAsn(tenantId, b, type) : fromPo(tenantId, b, type);
    }

    private Plan fromAsn(String tenantId, InboundOrderBody b, InboundOrderType type) {
        AsnHeader a = asns.findByTenantIdAndAsnNumber(tenantId, b.asnNumber())
                .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_ASN", "asnNumber: there is no ASN " + b.asnNumber()));
        if (!ASN_RECEIVABLE.contains(a.getStatus())) {
            throw new ApiException.BusinessRule("ASN_NOT_RECEIVABLE", "asnNumber: ASN " + a.getAsnNumber() + " is " + a.getStatus());
        }
        if (b.facilityCode() != null && !b.facilityCode().equals(a.getDestinationFacilityRef())) {
            throw new ApiException.BusinessRule("FACILITY_MISMATCH", "facilityCode: ASN " + a.getAsnNumber() + " ships to " + a.getDestinationFacilityRef());
        }
        Map<Long, String> poNumbers = new HashMap<>();
        Map<String, PoSnapshot> pos = new HashMap<>();
        for (AsnOrder o : asnOrders.findByTenantIdAndAsnIdOrderById(tenantId, a.getId())) {
            poNumbers.put(o.getId(), o.getPoNumber());
            pos.put(o.getPoNumber(), PoSnapshot.of(remote.purchaseOrder(tenantId, o.getPoNumber(), "asnNumber")));
        }
        Map<Long, BigDecimal> received = new HashMap<>();
        for (AsnReceiptProjection p : projections.findByTenantIdAndAsnId(tenantId, a.getId())) {
            received.merge(p.getAsnLineId(), p.getQuantityDelta(), BigDecimal::add);
        }
        List<Planned> planned = new ArrayList<>();
        for (AsnLine l : asnLines.findByTenantIdAndAsnIdOrderByLineNumber(tenantId, a.getId())) {
            BigDecimal open = l.getShippedQty().subtract(received.getOrDefault(l.getId(), BigDecimal.ZERO));
            if (open.signum() <= 0) {
                continue;
            }
            String poNumber = poNumbers.get(l.getAsnOrderId());
            PoSnapshot po = pos.get(poNumber);
            po.requireReceivable("asnNumber");
            PoSnapshot.Line pl = po.lines().get(l.getPoLineRef().intValue());
            BigDecimal pct = pl == null ? BigDecimal.ZERO : pl.overReceiptPct();
            BigDecimal base = pl == null ? BigDecimal.ONE : pl.baseUnitsPerUom();
            planned.add(new Planned(l.getItemRef(), po.legalEntityCode(), l.getPoLineRef().intValue(), l.getPoScheduleRef().intValue(), poNumber,
                    l.getId(), pct, open, l.getUomCode(), base));
        }
        if (planned.isEmpty()) {
            throw new ApiException.BusinessRule("NOTHING_TO_RECEIVE", "Everything on ASN " + a.getAsnNumber() + " was already received");
        }
        return new Plan(type, InboundOrder.SourceType.ASN, a.getId(), a.getAsnNumber(), a.getDestinationFacilityRef(), a.getSupplierRef(), a.getId(),
                a.getExpectedArrival(), planned);
    }

    private Plan fromPo(String tenantId, InboundOrderBody b, InboundOrderType type) {
        if (type.isRequiresAsn()) {
            throw new ApiException.BusinessRule("ASN_REQUIRED", "orderTypeCode: " + type.getCode() + " receives only against an ASN; give asnNumber");
        }
        PoSnapshot po = PoSnapshot.of(remote.purchaseOrder(tenantId, b.poNumber(), "poNumber"));
        po.requireReceivable("poNumber");
        String facility = b.facilityCode();
        if (facility == null) {
            Set<String> facilities = new java.util.TreeSet<>();
            po.lines().values().forEach(l -> l.schedules().stream().filter(PoSnapshot.Schedule::open).forEach(s -> facilities.add(s.facilityCode())));
            if (facilities.size() != 1) {
                throw new ApiException.BusinessRule("FACILITY_REQUIRED", "facilityCode: purchase order " + po.number() + " delivers to " + facilities
                        + "; say which facility receives");
            }
            facility = facilities.iterator().next();
        }
        List<Planned> planned = new ArrayList<>();
        java.time.LocalDate first = null;
        for (PoSnapshot.Line l : po.lines().values()) {
            if (!"OPEN".equals(l.status()) && !"PARTIAL".equals(l.status())) {
                continue;
            }
            for (PoSnapshot.Schedule s : l.schedules()) {
                if (s.open() && facility.equals(s.facilityCode()) && s.openQty().signum() > 0) {
                    planned.add(new Planned(l.itemCode(), po.legalEntityCode(), l.number(), s.number(), po.number(), null, l.overReceiptPct(),
                            s.openQty(), l.uomCode(), l.baseUnitsPerUom()));
                    if (s.dueDate() != null && (first == null || s.dueDate().isBefore(first))) {
                        first = s.dueDate();
                    }
                }
            }
        }
        if (planned.isEmpty()) {
            throw new ApiException.BusinessRule("NOTHING_TO_RECEIVE", "Purchase order " + po.number() + " has no open delivery to " + facility);
        }
        return new Plan(type, InboundOrder.SourceType.PURCHASE_ORDER, po.id(), po.number(), facility, po.supplierCode(), null,
                first == null ? null : first.atStartOfDay(java.time.ZoneOffset.UTC).toInstant(), planned);
    }

    /** Cancel an order nothing was received against (no receipt other than cancelled ones). */
    public long cancel(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.SUPERVISE, number, comment, ctx -> {
            InboundOrder o = lock(ctx.tenantId(), number);
            if (o.getStatus() != InboundOrder.Status.OPEN || receipts.existsByTenantIdAndOrderIdAndStatusNot(ctx.tenantId(), o.getId(), Receipt.Status.CANCELLED)) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Inbound order " + number + " is " + o.getStatus()
                        + "; only an OPEN order without receipts can be cancelled (close it instead)");
            }
            ReceivingService.requireComment(comment);
            return transition(ctx, o, InboundOrder.Status.CANCELLED, "InboundOrderCancelled", comment, null);
        });
    }

    /**
     * Close: RECEIVED, or RECEIVING with a comment (short). Lines that arrived short get a SHORTAGE discrepancy on their
     * last receipt line; an ASN the order was built from closes too.
     */
    public long close(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.SUPERVISE, number, comment, ctx -> {
            InboundOrder o = lock(ctx.tenantId(), number);
            if (o.getStatus() != InboundOrder.Status.RECEIVING && o.getStatus() != InboundOrder.Status.RECEIVED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Inbound order " + number + " is " + o.getStatus()
                        + "; only an order that is RECEIVING or RECEIVED can be closed");
            }
            if (receipts.existsByTenantIdAndOrderIdAndStatus(ctx.tenantId(), o.getId(), Receipt.Status.OPEN)) {
                throw new ApiException.Conflict("RECEIPT_STILL_OPEN", "Confirm or cancel the open receipt of " + number + " first");
            }
            List<Map<String, Object>> shortLines = new ArrayList<>();
            for (InboundOrderLine l : lines.findByTenantIdAndOrderIdOrderByLineNumber(ctx.tenantId(), o.getId())) {
                BigDecimal missing = l.getExpectedQty().subtract(l.getReceivedQty());
                if (missing.signum() <= 0) {
                    continue;
                }
                shortLines.add(Map.of("lineNumber", l.getLineNumber(), "itemCode", l.getItemRef(), "missingQty", missing.toPlainString()));
                List<ReceiptLine> got = receiptLines.findByTenantIdAndOrderLineIdOrderById(ctx.tenantId(), l.getId()).stream()
                        .filter(r -> r.getStatus() == ReceiptLine.Status.CONFIRMED).toList();
                if (!got.isEmpty()) {
                    ReceiptDiscrepancy d = new ReceiptDiscrepancy(ctx.tenantId(), got.getLast().getId(), ReceiptDiscrepancy.Type.SHORTAGE,
                            l.getExpectedQty(), l.getReceivedQty());
                    d.setStatus(ReceiptDiscrepancy.Status.OPEN);
                    d.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                    discrepancies.save(d);
                }
            }
            if (!shortLines.isEmpty()) {
                ReceivingService.requireComment(comment);
            }
            long id = transition(ctx, o, InboundOrder.Status.CLOSED, shortLines.isEmpty() ? "InboundOrderClosed" : "InboundOrderClosedShort",
                    comment, shortLines);
            if (o.getAsnRef() != null) {
                asnService.closeFromOrder(ctx, o.getAsnRef(), shortLines.isEmpty() ? "ORDER_CLOSED" : "CLOSED_SHORT", comment);
            }
            return id;
        });
    }

    long transition(CommandRunner.Ctx ctx, InboundOrder o, InboundOrder.Status to, String event, String comment, List<Map<String, Object>> shortLines) {
        String from = o.getStatus().name();
        o.setStatus(to);
        o.touch(ctx.who(), ctx.now());
        orders.saveAndFlush(o);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("inboundNumber", o.getInboundNumber());
        d.put("facilityCode", o.getFacilityRef());
        d.put("sourceNumber", o.getSourceNumber());
        d.put("from", from);
        if (shortLines != null && !shortLines.isEmpty()) {
            d.put("shortLines", shortLines);
        }
        journal.event(ctx.tenantId(), "InboundOrder", o.getId(), o.version(), o.getInboundNumber(), event, BusinessAudit.Operation.UPDATE,
                "inbound-order." + to.name().toLowerCase(), to.name(), comment, d);
        return o.getId();
    }

    InboundOrder lock(String tenantId, String number) {
        InboundOrder o = orders.findByTenantIdAndInboundNumber(tenantId, number).orElseThrow(() -> new ApiException.NotFound("Inbound order", number));
        return orders.lockById(o.getId());
    }
}
