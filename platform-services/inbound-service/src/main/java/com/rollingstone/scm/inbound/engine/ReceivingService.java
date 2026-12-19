package com.rollingstone.scm.inbound.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.inbound.asn.AsnHandlingUnit;
import com.rollingstone.scm.inbound.asn.AsnHeader;
import com.rollingstone.scm.inbound.asn.AsnLine;
import com.rollingstone.scm.inbound.asn.AsnReceiptProjection;
import com.rollingstone.scm.inbound.change.BusinessAudit;
import com.rollingstone.scm.inbound.common.error.ApiException;
import com.rollingstone.scm.inbound.common.security.Permission;
import com.rollingstone.scm.inbound.engine.InboundRequests.OpenReceiptBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.ReceiptLineBody;
import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.InboundOrderType;
import com.rollingstone.scm.inbound.receiving.InboundOrder;
import com.rollingstone.scm.inbound.receiving.InboundOrderLine;
import com.rollingstone.scm.inbound.receiving.PutawayPlan;
import com.rollingstone.scm.inbound.receiving.PutawayWork;
import com.rollingstone.scm.inbound.receiving.Receipt;
import com.rollingstone.scm.inbound.receiving.ReceiptCommand;
import com.rollingstone.scm.inbound.receiving.ReceiptDiscrepancy;
import com.rollingstone.scm.inbound.receiving.ReceiptHu;
import com.rollingstone.scm.inbound.receiving.ReceiptHuContent;
import com.rollingstone.scm.inbound.receiving.ReceiptLine;
import com.rollingstone.scm.inbound.remote.RemoteServices;
import com.rollingstone.scm.inbound.tenant.TenantContext;

/**
 * Receipts: one unloading at a dock for an inbound order. Lines are counted while the receipt is OPEN (nothing leaves
 * this service yet); confirming it, in ONE transaction:
 * <ul>
 *   <li>adds the counted quantities to the inbound order lines (DAMAGE and OVERAGE discrepancies),</li>
 *   <li>writes the command log: INVENTORY_RECEIPT (accepted quantity onto stock) and PO_RECEIPT (everything that
 *       arrived, the rejected part as damaged) per line, PENDING,</li>
 *   <li>adds what arrived to the ASN (asn_receipt_projection) and moves the ASN and the order on,</li>
 *   <li>makes putaway tasks when the order type wants them (WAITING_STOCK until inventory confirms).</li>
 * </ul>
 * The dispatcher then sends the commands; the receipt shows per line and target PENDING / CONFIRMED / FAILED.
 * More than the expected quantity plus the purchase order's tolerance is refused at the dock.
 */
@Service
public class ReceivingService {

    private final CommandRunner runner;
    private final TenantContext tenants;
    private final RemoteServices remote;
    private final Numbers numbers;
    private final InboundJournal journal;
    private final AsnService asnService;
    private final ReceiptDispatcher dispatcher;
    private final InboundOrder.Repository orders;
    private final InboundOrderLine.Repository orderLines;
    private final InboundOrderType.Repository types;
    private final Receipt.Repository receipts;
    private final ReceiptLine.Repository lines;
    private final ReceiptHu.Repository hus;
    private final ReceiptHuContent.Repository huContents;
    private final ReceiptCommand.Repository commands;
    private final ReceiptDiscrepancy.Repository discrepancies;
    private final PutawayPlan.Repository plans;
    private final PutawayWork.Repository works;
    private final AsnHeader.Repository asns;
    private final AsnLine.Repository asnLines;
    private final AsnHandlingUnit.Repository asnUnits;
    private final AsnReceiptProjection.Repository projections;

    public ReceivingService(CommandRunner runner, TenantContext tenants, RemoteServices remote, Numbers numbers, InboundJournal journal,
                            AsnService asnService, ReceiptDispatcher dispatcher, InboundOrder.Repository orders,
                            InboundOrderLine.Repository orderLines, InboundOrderType.Repository types, Receipt.Repository receipts,
                            ReceiptLine.Repository lines, ReceiptHu.Repository hus, ReceiptHuContent.Repository huContents,
                            ReceiptCommand.Repository commands, ReceiptDiscrepancy.Repository discrepancies, PutawayPlan.Repository plans,
                            PutawayWork.Repository works, AsnHeader.Repository asns, AsnLine.Repository asnLines,
                            AsnHandlingUnit.Repository asnUnits, AsnReceiptProjection.Repository projections) {
        this.runner = runner;
        this.tenants = tenants;
        this.remote = remote;
        this.numbers = numbers;
        this.journal = journal;
        this.asnService = asnService;
        this.dispatcher = dispatcher;
        this.orders = orders;
        this.orderLines = orderLines;
        this.types = types;
        this.receipts = receipts;
        this.lines = lines;
        this.hus = hus;
        this.huContents = huContents;
        this.commands = commands;
        this.discrepancies = discrepancies;
        this.plans = plans;
        this.works = works;
        this.asns = asns;
        this.asnLines = asnLines;
        this.asnUnits = asnUnits;
        this.projections = projections;
    }

    static void requireComment(String comment) {
        if (comment == null || comment.isBlank()) {
            throw new ApiException.BusinessRule("COMMENT_REQUIRED", "Say why (comment)");
        }
    }

    /** Start unloading: OPEN or RECEIVING orders only; an ANNOUNCED ASN is checked in (ARRIVED) on the way. */
    public CommandRunner.Result open(String tenant, String orderNumber, OpenReceiptBody b, String key, String source) {
        return runner.run(tenant, Permission.RECEIVE, "receipt.open:" + orderNumber, key, source, orderNumber, b, ctx -> {
            InboundOrder o = orders.findByTenantIdAndInboundNumber(ctx.tenantId(), orderNumber)
                    .orElseThrow(() -> new ApiException.NotFound("Inbound order", orderNumber));
            o = orders.lockById(o.getId());
            if (!InboundOrderService.ACTIVE.contains(o.getStatus())) {
                throw new ApiException.Conflict("ORDER_NOT_RECEIVABLE", "Inbound order " + orderNumber + " is " + o.getStatus());
            }
            if (receipts.existsByTenantIdAndOrderIdAndStatus(ctx.tenantId(), o.getId(), Receipt.Status.OPEN)) {
                throw new ApiException.Conflict("RECEIPT_ALREADY_OPEN", "Inbound order " + orderNumber + " already has an open receipt");
            }
            if (o.getAsnRef() != null) {
                AsnHeader a = asns.lockById(o.getAsnRef());
                if (a.getStatus() == AsnHeader.Status.ANNOUNCED) {
                    asnService.transition(ctx, a, AsnHeader.Status.ARRIVED, "RECEIPT_OPENED", "AsnArrived", null);
                }
            }
            Receipt r = new Receipt(ctx.tenantId(), o.getId(), numbers.next("RCV"), ctx.now());
            r.setDockRef(b == null ? null : b.dockCode());
            r.setStatus(Receipt.Status.OPEN);
            r.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            receipts.saveAndFlush(r);
            journal.receiptStatus(ctx, r, null, "OPENED");
            journal.event(ctx.tenantId(), "Receipt", r.getId(), r.version(), r.getReceiptNumber(), "ReceiptOpened", BusinessAudit.Operation.CREATE,
                    "receipt.open", r.getStatus().name(), null, Map.of("receiptNumber", r.getReceiptNumber(), "inboundNumber", orderNumber,
                            "facilityCode", o.getFacilityRef(), "dockCode", r.getDockRef() == null ? "" : r.getDockRef()));
            return r.getId();
        });
    }

    /** Count one line. The receiving location must be usable in the order's facility. Idempotency-Key. */
    public CommandRunner.Result addLine(String tenant, String receiptNumber, ReceiptLineBody b, String key, String source) {
        String tenantId = tenants.operate(tenant, Permission.RECEIVE).tenantId();
        Receipt peek = receipts.findByTenantIdAndReceiptNumber(tenantId, receiptNumber).orElseThrow(() -> new ApiException.NotFound("Receipt", receiptNumber));
        InboundOrder order = orders.findByTenantIdAndId(tenantId, peek.getOrderId()).orElseThrow();
        remote.location(tenantId, order.getFacilityRef(), b.receivingLocationCode(), true, "receivingLocationCode");
        return runner.run(tenant, Permission.RECEIVE, "receipt.line:" + receiptNumber, key, source, receiptNumber, b, ctx -> {
            Receipt r = receipts.lockById(peek.getId());
            requireOpen(r);
            InboundOrderLine ol = orderLines.findByTenantIdAndOrderIdOrderByLineNumber(ctx.tenantId(), r.getOrderId()).stream()
                    .filter(l -> l.getLineNumber().equals(b.orderLineNumber())).findFirst()
                    .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_ORDER_LINE", "orderLineNumber: inbound order "
                            + order.getInboundNumber() + " has no line " + b.orderLineNumber()));
            BigDecimal rejected = b.rejectedQty() == null ? BigDecimal.ZERO : b.rejectedQty();
            if (rejected.compareTo(b.quantity()) > 0) {
                throw new ApiException.BusinessRule("INVALID_REJECTED_QTY", "rejectedQty cannot be more than quantity");
            }
            // already confirmed on the order line + counted on this receipt + now: at most expected plus the tolerance
            BigDecimal counted = lines.findByTenantIdAndReceiptIdOrderByLineNumber(ctx.tenantId(), r.getId()).stream()
                    .filter(l -> l.getOrderLineId().equals(ol.getId())).map(ReceiptLine::getActualQty).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal max = ol.getExpectedQty().add(ol.getExpectedQty().multiply(ol.getOverReceiptPct()).movePointLeft(2));
            BigDecimal total = ol.getReceivedQty().add(counted).add(b.quantity());
            if (total.compareTo(max) > 0) {
                throw new ApiException.BusinessRule("OVER_RECEIPT_NOT_ALLOWED", "Line " + ol.getLineNumber() + " expects "
                        + plain(ol.getExpectedQty()) + " " + ol.getUomCode() + " (tolerance " + plain(ol.getOverReceiptPct()) + "%); "
                        + plain(total) + " would be received. Refuse the excess at the dock.");
            }
            int next = lines.findByTenantIdAndReceiptIdOrderByLineNumber(ctx.tenantId(), r.getId()).stream()
                    .mapToInt(ReceiptLine::getLineNumber).max().orElse(0) + 1;
            ReceiptLine l = new ReceiptLine(ctx.tenantId(), r.getOrderId(), r.getId(), ol.getId(), next);
            l.setActualQty(b.quantity());
            l.setAcceptedQty(b.quantity().subtract(rejected));
            l.setRejectedQty(rejected);
            l.setLotCode(b.lotCode());
            l.setExpiresOn(b.expiresOn());
            l.setReceivingLocationRef(b.receivingLocationCode());
            AsnHandlingUnit pkg = null;
            if (b.asnPackageCode() != null) {
                pkg = order.getAsnRef() == null ? null
                        : asnUnits.findByTenantIdAndAsnIdAndPackageCode(ctx.tenantId(), order.getAsnRef(), b.asnPackageCode()).orElse(null);
                if (pkg == null) {
                    throw new ApiException.BusinessRule("UNKNOWN_ASN_PACKAGE", "asnPackageCode: " + (order.getAsnRef() == null
                            ? "this inbound order has no ASN" : "the ASN has no package " + b.asnPackageCode()));
                }
            }
            l.setStatus(ReceiptLine.Status.OPEN);
            l.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            lines.save(l);
            // the supplier's pallet label (SSCC, else its package code) becomes the LPN when the associate scans none
            String lpn = b.lpn() != null ? b.lpn() : pkg == null ? null : pkg.getSscc() != null ? pkg.getSscc() : pkg.getPackageCode();
            if (lpn != null && l.getAcceptedQty().signum() > 0) {
                ReceiptHu hu = hus.findByTenantIdAndReceiptIdAndLpn(ctx.tenantId(), r.getId(), lpn).orElseGet(() -> {
                    ReceiptHu h = new ReceiptHu(ctx.tenantId(), r.getId(), lpn);
                    h.setStatus("RECEIVED");
                    h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                    return hus.save(h);
                });
                if (pkg != null) {
                    hu.setAsnHuRef(pkg.getId());
                    hus.save(hu);
                }
                ReceiptHuContent c = new ReceiptHuContent(ctx.tenantId(), r.getId(), hu.getId(), l.getId(), l.getAcceptedQty());
                c.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                huContents.save(c);
            }
            r.touch(ctx.who(), ctx.now());
            receipts.save(r);
            return r.getId();
        });
    }

    /** Take back a line counted by mistake (the receipt is still OPEN, nothing was sent). */
    public long removeLine(String tenant, String receiptNumber, int lineNumber) {
        return runner.decide(tenant, Permission.RECEIVE, receiptNumber, lineNumber, ctx -> {
            Receipt r = lockReceipt(ctx.tenantId(), receiptNumber);
            requireOpen(r);
            ReceiptLine l = lines.findByTenantIdAndReceiptIdOrderByLineNumber(ctx.tenantId(), r.getId()).stream()
                    .filter(x -> x.getLineNumber() == lineNumber).findFirst()
                    .orElseThrow(() -> new ApiException.NotFound("Receipt line", receiptNumber + "/" + lineNumber));
            for (ReceiptHuContent c : huContents.findByTenantIdAndReceiptLineId(ctx.tenantId(), l.getId())) {
                huContents.delete(c);
            }
            lines.delete(l);
            huContents.flush();
            for (ReceiptHu h : hus.findByTenantIdAndReceiptIdOrderById(ctx.tenantId(), r.getId())) {
                if (huContents.findByTenantIdAndReceiptId(ctx.tenantId(), r.getId()).stream().noneMatch(c -> c.getHuId().equals(h.getId()))) {
                    hus.delete(h);
                }
            }
            r.touch(ctx.who(), ctx.now());
            receipts.save(r);
            return r.getId();
        });
    }

    /** Unloading stopped before confirming: OPEN -> CANCELLED (nothing was sent anywhere). */
    public long cancel(String tenant, String receiptNumber, String comment) {
        return runner.decide(tenant, Permission.RECEIVE, receiptNumber, comment, ctx -> {
            Receipt r = lockReceipt(ctx.tenantId(), receiptNumber);
            requireOpen(r);
            requireComment(comment);
            return status(ctx, r, Receipt.Status.CANCELLED, "CANCELLED", "ReceiptCancelled", comment, Map.of());
        });
    }

    /** Confirm the receipt (see the class comment), then send its commands at once; the scheduler retries the rest. */
    public long confirm(String tenant, String receiptNumber, String comment) {
        long id = runner.decide(tenant, Permission.RECEIVE, receiptNumber, comment, ctx -> confirmInTx(ctx, receiptNumber, comment));
        dispatcher.sendReceipt(id);
        return id;
    }

    private long confirmInTx(CommandRunner.Ctx ctx, String receiptNumber, String comment) {
        String t = ctx.tenantId();
        Receipt r = lockReceipt(t, receiptNumber);
        requireOpen(r);
        List<ReceiptLine> counted = lines.findByTenantIdAndReceiptIdOrderByLineNumber(t, r.getId());
        if (counted.isEmpty()) {
            throw new ApiException.BusinessRule("NOTHING_RECEIVED", "Receipt " + receiptNumber + " has no lines; count something or cancel it");
        }
        InboundOrder o = orders.lockById(r.getOrderId());
        InboundOrderType type = types.findByTenantIdAndId(t, o.getOrderTypeId()).orElseThrow();
        Map<Long, InboundOrderLine> byId = new HashMap<>();
        orderLines.findByTenantIdAndOrderIdOrderByLineNumber(t, o.getId()).forEach(l -> byId.put(l.getId(), l));
        PutawayPlan plan = null;
        List<Map<String, Object>> data = new ArrayList<>();
        for (ReceiptLine l : counted) {
            InboundOrderLine ol = byId.get(l.getOrderLineId());
            BigDecimal before = ol.getReceivedQty();
            ol.setReceivedQty(before.add(l.getActualQty()));
            ol.touch(ctx.who(), ctx.now());
            orderLines.save(ol);
            l.setStatus(ReceiptLine.Status.CONFIRMED);
            l.touch(ctx.who(), ctx.now());
            lines.save(l);
            if (l.getRejectedQty().signum() > 0) {
                discrepancy(ctx, l, ReceiptDiscrepancy.Type.DAMAGE, l.getActualQty(), l.getAcceptedQty());
            }
            if (ol.getReceivedQty().compareTo(ol.getExpectedQty()) > 0 && before.compareTo(ol.getExpectedQty()) <= 0) {
                discrepancy(ctx, l, ReceiptDiscrepancy.Type.OVERAGE, ol.getExpectedQty(), ol.getReceivedQty());
            }
            UUID poCommand = UUID.randomUUID();
            if (l.getAcceptedQty().signum() > 0) {
                command(ctx, l, ReceiptCommand.Type.INVENTORY_RECEIPT, UUID.randomUUID(), stockUnits(ol, l.getAcceptedQty()));   // inventory counts in the base unit
            }
            command(ctx, l, ReceiptCommand.Type.PO_RECEIPT, poCommand, l.getActualQty());
            if (ol.getAsnLineRef() != null) {
                AsnReceiptProjection p = new AsnReceiptProjection(t, o.getAsnRef(), ol.getAsnLineRef(), InboundJournal.bytes(poCommand), r.getId(),
                        l.getActualQty(), ctx.now());
                p.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                projections.save(p);
            }
            if (type.isPutawayRequired() && l.getAcceptedQty().signum() > 0) {
                if (plan == null) {
                    plan = new PutawayPlan(t, r.getId(), numbers.next("PA"), ctx.now());
                    plan.setStatus(PutawayPlan.Status.OPEN);
                    plan.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                    plan = plans.save(plan);
                }
                PutawayWork w = new PutawayWork(t, r.getId(), plan.getId(), l.getId(), numbers.next("PW"));
                w.setSourceLocationRef(l.getReceivingLocationRef());
                w.setPlannedQty(stockUnits(ol, l.getAcceptedQty()));
                w.setConfirmedQty(BigDecimal.ZERO);
                w.setStatus(PutawayWork.Status.WAITING_STOCK);
                w.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                works.save(w);
            }
            data.add(Map.of("lineNumber", l.getLineNumber(), "orderLineNumber", ol.getLineNumber(), "itemCode", ol.getItemRef(),
                    "acceptedQty", plain(l.getAcceptedQty()), "rejectedQty", plain(l.getRejectedQty()), "uomCode", ol.getUomCode(),
                    "locationCode", l.getReceivingLocationRef(), "poNumber", ol.getPoNumber() == null ? "" : ol.getPoNumber()));
        }
        orderLines.flush();
        boolean complete = byId.values().stream().allMatch(l -> l.getReceivedQty().compareTo(l.getExpectedQty()) >= 0);
        InboundOrder.Status next = complete ? InboundOrder.Status.RECEIVED : InboundOrder.Status.RECEIVING;
        if (o.getStatus() != next) {
            String from = o.getStatus().name();
            o.setStatus(next);
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            journal.event(t, "InboundOrder", o.getId(), o.version(), o.getInboundNumber(), "InboundOrder" + (complete ? "Received" : "Receiving"),
                    BusinessAudit.Operation.UPDATE, "inbound-order." + next.name().toLowerCase(), next.name(), null,
                    Map.of("inboundNumber", o.getInboundNumber(), "from", from));
        }
        if (o.getAsnRef() != null) {
            advanceAsn(ctx, o.getAsnRef());
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("receiptNumber", r.getReceiptNumber());
        d.put("inboundNumber", o.getInboundNumber());
        d.put("facilityCode", o.getFacilityRef());
        d.put("sourceNumber", o.getSourceNumber());
        d.put("lines", data);
        r.setClosedAt(ctx.now());
        return status(ctx, r, Receipt.Status.CONFIRMED, "CONFIRMED", "ReceiptConfirmed", comment, d);
    }

    /** ANNOUNCED / ARRIVED -> RECEIVING on the first receipt, RECEIVED when every shipped line has arrived. */
    private void advanceAsn(CommandRunner.Ctx ctx, long asnId) {
        AsnHeader a = asns.lockById(asnId);
        Map<Long, BigDecimal> got = new HashMap<>();
        projections.findByTenantIdAndAsnId(ctx.tenantId(), asnId).forEach(p -> got.merge(p.getAsnLineId(), p.getQuantityDelta(), BigDecimal::add));
        boolean all = asnLines.findByTenantIdAndAsnIdOrderByLineNumber(ctx.tenantId(), asnId).stream()
                .allMatch(l -> got.getOrDefault(l.getId(), BigDecimal.ZERO).compareTo(l.getShippedQty()) >= 0);
        AsnHeader.Status to = all ? AsnHeader.Status.RECEIVED : AsnHeader.Status.RECEIVING;
        if (a.getStatus() != to && a.getStatus() != AsnHeader.Status.CLOSED && a.getStatus() != AsnHeader.Status.CANCELLED) {
            asnService.transition(ctx, a, to, "RECEIPT", all ? "AsnReceived" : "AsnReceiving", null);
        }
    }

    private void discrepancy(CommandRunner.Ctx ctx, ReceiptLine l, ReceiptDiscrepancy.Type type, BigDecimal expected, BigDecimal actual) {
        ReceiptDiscrepancy d = new ReceiptDiscrepancy(ctx.tenantId(), l.getId(), type, expected, actual);
        d.setStatus(ReceiptDiscrepancy.Status.OPEN);
        d.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        discrepancies.save(d);
    }

    private void command(CommandRunner.Ctx ctx, ReceiptLine l, ReceiptCommand.Type type, UUID id, BigDecimal qty) {
        ReceiptCommand c = new ReceiptCommand(ctx.tenantId(), l.getId(), InboundJournal.bytes(id), type, qty, ctx.now());
        c.setStatus(ReceiptCommand.Status.PENDING);
        c.setAttempts(0);
        c.setNextAttemptAt(dispatcher.firstPickup(ctx.now()));
        c.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        commands.save(c);
    }

    private long status(CommandRunner.Ctx ctx, Receipt r, Receipt.Status to, String reason, String event, String comment, Map<String, Object> data) {
        String from = r.getStatus().name();
        r.setStatus(to);
        r.touch(ctx.who(), ctx.now());
        receipts.saveAndFlush(r);
        journal.receiptStatus(ctx, r, from, reason);
        journal.event(ctx.tenantId(), "Receipt", r.getId(), r.version(), r.getReceiptNumber(), event, BusinessAudit.Operation.UPDATE,
                "receipt." + to.name().toLowerCase(), to.name(), comment, data);
        return r.getId();
    }

    private Receipt lockReceipt(String tenantId, String number) {
        Receipt r = receipts.findByTenantIdAndReceiptNumber(tenantId, number).orElseThrow(() -> new ApiException.NotFound("Receipt", number));
        return receipts.lockById(r.getId());
    }

    private static void requireOpen(Receipt r) {
        if (r.getStatus() != Receipt.Status.OPEN) {
            throw new ApiException.Conflict("RECEIPT_NOT_OPEN", "Receipt " + r.getReceiptNumber() + " is " + r.getStatus());
        }
    }

    static String plain(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    /** Order-unit quantity (CS24) in stock units (EA): what inventory receives and putaway moves. */
    static BigDecimal stockUnits(InboundOrderLine ol, BigDecimal qty) {
        BigDecimal f = ol.getBaseUnitsPerUom() == null || ol.getBaseUnitsPerUom().signum() <= 0 ? BigDecimal.ONE : ol.getBaseUnitsPerUom();
        return qty.multiply(f).stripTrailingZeros();
    }
}
