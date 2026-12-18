package com.rollingstone.scm.purchaseorder.engine;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.purchaseorder.change.BusinessAudit;
import com.rollingstone.scm.purchaseorder.common.error.ApiException;
import com.rollingstone.scm.purchaseorder.common.security.Permission;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.CancellationBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.HoldBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ResolveBody;
import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.order.DeliverySchedule;
import com.rollingstone.scm.purchaseorder.order.PoAcknowledgment;
import com.rollingstone.scm.purchaseorder.order.PoCancellation;
import com.rollingstone.scm.purchaseorder.order.PoHold;
import com.rollingstone.scm.purchaseorder.order.PoReceiptDiscrepancy;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder.Status;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrderLine;

/**
 * What happens to an order besides its main flow:
 * <ul>
 *   <li>line cancellations once the supplier has the order: the buyer asks, a procurement manager other than the
 *       requester decides; approval applies it at once (never more than is still open), the latest deliveries first;</li>
 *   <li>holds (quality, finance, supplier, compliance): while one is active nothing is approved, issued, changed or
 *       received;</li>
 *   <li>receipt discrepancies: the buyer investigates, resolves or waives them (with a note).</li>
 * </ul>
 */
@Service
public class OrderControlService {

    public enum HoldType { QUALITY, FINANCE, SUPPLIER, COMPLIANCE, OTHER }

    private static final EnumSet<Status> NOT_YET_WITH_SUPPLIER = EnumSet.of(Status.DRAFT, Status.PENDING_APPROVAL, Status.APPROVED);

    private final CommandRunner runner;
    private final OrderJournal journal;
    private final OrderBuilder builder;
    private final Numbers numbers;
    private final PurchaseOrder.Repository orders;
    private final PurchaseOrderLine.Repository lines;
    private final DeliverySchedule.Repository schedules;
    private final PoAcknowledgment.Repository acks;
    private final PoCancellation.Repository cancellations;
    private final PoHold.Repository holds;
    private final PoReceiptDiscrepancy.Repository discrepancies;

    public OrderControlService(CommandRunner runner, OrderJournal journal, OrderBuilder builder, Numbers numbers, PurchaseOrder.Repository orders,
                               PurchaseOrderLine.Repository lines, DeliverySchedule.Repository schedules, PoAcknowledgment.Repository acks,
                               PoCancellation.Repository cancellations, PoHold.Repository holds, PoReceiptDiscrepancy.Repository discrepancies) {
        this.runner = runner;
        this.journal = journal;
        this.builder = builder;
        this.numbers = numbers;
        this.orders = orders;
        this.lines = lines;
        this.schedules = schedules;
        this.acks = acks;
        this.cancellations = cancellations;
        this.holds = holds;
        this.discrepancies = discrepancies;
    }

    // ------------------------------------------------------------------ line cancellations

    /** Asks to cancel part of a line of an order the supplier has (Idempotency-Key). */
    public CommandRunner.Result requestCancellation(String tenant, String number, CancellationBody b, String key, String source) {
        return runner.run(tenant, Permission.BUY, "po.cancellation", key, source, number, b, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            if (NOT_YET_WITH_SUPPLIER.contains(po.getStatus())) {
                throw new ApiException.Conflict("CHANGE_INSTEAD", "Purchase order " + po.getPoNumber() + " is " + po.getStatus()
                        + " and not with the supplier yet: change or cancel the order instead");
            }
            OrderJournal.require(po, "a cancellation request", Status.ISSUED, Status.ACKNOWLEDGED, Status.PARTIALLY_RECEIVED);
            PurchaseOrderLine line = line(ctx, po, b.lineNumber());
            if (line.getStatus() == PurchaseOrderLine.Status.CANCELLED || line.getStatus() == PurchaseOrderLine.Status.CLOSED
                    || line.getStatus() == PurchaseOrderLine.Status.RECEIVED) {
                throw new ApiException.BusinessRule("LINE_NOT_OPEN", "line " + b.lineNumber() + " is " + line.getStatus());
            }
            BigDecimal pending = cancellations.findByTenantIdAndPoLineIdAndStatus(ctx.tenantId(), line.getId(), PoCancellation.Status.REQUESTED)
                    .stream().map(PoCancellation::getRequestedQty).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal free = line.openQty().subtract(pending);
            if (b.quantity().compareTo(free) > 0) {
                throw new ApiException.BusinessRule("CANCEL_MORE_THAN_OPEN", "line " + b.lineNumber() + ": only " + OrderRules.text(free) + " "
                        + line.getUomCode() + " is still open" + (pending.signum() > 0 ? " (" + OrderRules.text(pending) + " already asked for)" : ""));
            }
            PoCancellation c = new PoCancellation(ctx.tenantId(), po.getId(), line.getId(), numbers.next("PCR"), b.quantity(),
                    b.reasonCode(), ctx.now());
            c.setStatus(PoCancellation.Status.REQUESTED);
            c.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            cancellations.saveAndFlush(c);
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderCancellationRequested", BusinessAudit.Operation.UPDATE, "orders.cancellation-requested", null,
                    Map.of("requestNumber", c.getRequestNumber(), "lineNumber", line.getLineNumber(), "quantity", OrderRules.plain(b.quantity()),
                            "reasonCode", b.reasonCode()));
            return c.getId();
        });
    }

    /** Approves and applies a cancellation (procurement manager, not the requester). */
    public long approveCancellation(String tenant, String requestNumber, String comment) {
        return runner.decide(tenant, Permission.APPROVE_CANCELLATION, requestNumber, comment, ctx -> {
            PoCancellation c = pending(ctx, requestNumber);
            PurchaseOrder po = orders.lockById(c.getPoId());
            PurchaseOrderLine line = lines.findById(c.getPoLineId()).orElseThrow();
            BigDecimal qty = c.getRequestedQty().min(line.openQty());
            if (qty.signum() <= 0) {
                throw new ApiException.Conflict("NOTHING_LEFT_TO_CANCEL", "Everything on line " + line.getLineNumber()
                        + " has arrived meanwhile; reject request " + c.getRequestNumber());
            }
            line.setCancelledQty(line.getCancelledQty().add(qty));
            BigDecimal left = qty;
            List<DeliverySchedule> sched = schedules.findByTenantIdAndPoLineIdOrderByScheduleNumber(ctx.tenantId(), line.getId()).stream()
                    .sorted(Comparator.comparing(DeliverySchedule::getRequestedDeliveryDate).thenComparing(DeliverySchedule::getScheduleNumber).reversed())
                    .toList();
            for (DeliverySchedule s : sched) {
                BigDecimal take = left.min(s.openQty());
                if (take.signum() > 0) {
                    s.setCancelledQty(s.getCancelledQty().add(take));
                    s.setStatus(OrderRules.scheduleStatus(s));
                    s.touch(ctx.who(), ctx.now());
                    left = left.subtract(take);
                }
            }
            line.setStatus(OrderRules.lineStatus(line));
            line.touch(ctx.who(), ctx.now());
            c.setApprovedQty(qty);
            c.setStatus(PoCancellation.Status.APPLIED);
            c.setAppliedAt(ctx.now());
            c.touch(ctx.who(), ctx.now());
            lines.flush();
            builder.recompute(ctx, po);
            boolean acknowledged = acks.findByTenantIdAndPoIdOrderById(ctx.tenantId(), po.getId()).stream()
                    .anyMatch(a -> a.getAckStatus() == PoAcknowledgment.Status.ACCEPTED || a.getAckStatus() == PoAcknowledgment.Status.PARTIAL);
            Status after = OrderRules.receivingStatus(lines.findByTenantIdAndPoIdOrderByLineNumber(ctx.tenantId(), po.getId()), acknowledged);
            if (after != po.getStatus()) {
                journal.status(ctx, po, after, "LINE_CANCELLED");
            }
            journal.save(ctx, po);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("requestNumber", c.getRequestNumber());
            data.put("lineNumber", line.getLineNumber());
            data.put("requestedQty", OrderRules.plain(c.getRequestedQty()));
            data.put("cancelledQty", OrderRules.plain(qty));
            journal.event(ctx, po, "PurchaseOrderLineCancelled", BusinessAudit.Operation.APPROVE, "orders.line-cancelled", comment, data);
            return po.getId();
        });
    }

    /** Rejects a cancellation request (comment required). */
    public long rejectCancellation(String tenant, String requestNumber, String comment) {
        OrderService.requireComment(comment, "Say why the cancellation is rejected");
        return runner.decide(tenant, Permission.APPROVE_CANCELLATION, requestNumber, comment, ctx -> {
            PoCancellation c = pending(ctx, requestNumber);
            PurchaseOrder po = orders.lockById(c.getPoId());
            c.setStatus(PoCancellation.Status.REJECTED);
            c.touch(ctx.who(), ctx.now());
            cancellations.save(c);
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderCancellationRejected", BusinessAudit.Operation.REJECT, "orders.cancellation-rejected", comment,
                    Map.of("requestNumber", c.getRequestNumber()));
            return po.getId();
        });
    }

    private PoCancellation pending(CommandRunner.Ctx ctx, String requestNumber) {
        PoCancellation c = cancellations.findByTenantIdAndRequestNumber(ctx.tenantId(), requestNumber.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Cancellation request", requestNumber));
        if (c.getStatus() != PoCancellation.Status.REQUESTED) {
            throw new ApiException.Conflict("INVALID_TRANSITION", "Cancellation request " + c.getRequestNumber() + " is " + c.getStatus());
        }
        if (ctx.actor().wrote(c.getCreatedBy())) {
            throw new ApiException.Forbidden("FOUR_EYES_REQUIRED", "You asked for cancellation " + c.getRequestNumber() + "; someone else must decide it");
        }
        return c;
    }

    // ------------------------------------------------------------------ holds

    public long placeHold(String tenant, String number, HoldBody b) {
        HoldType type = OrderRules.parse(HoldType.class, b.holdType(), "holdType");
        return runner.decide(tenant, Permission.HOLD, number, b, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            if (OrderRules.FINAL.contains(po.getStatus())) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Purchase order " + po.getPoNumber() + " is " + po.getStatus());
            }
            boolean active = holds.findByTenantIdAndPoIdOrderById(ctx.tenantId(), po.getId()).stream()
                    .anyMatch(h -> h.active() && h.getHoldType().equals(type.name()));
            if (active) {
                throw new ApiException.Conflict("HOLD_ALREADY_ACTIVE", "Purchase order " + po.getPoNumber() + " already has an active " + type + " hold");
            }
            PoHold h = new PoHold(ctx.tenantId(), po.getId(), type.name(), b.reasonCode(), ctx.now());
            h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            holds.saveAndFlush(h);
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderHoldPlaced", BusinessAudit.Operation.UPDATE, "orders.hold-placed", null,
                    Map.of("holdId", h.getId(), "holdType", type.name(), "reasonCode", b.reasonCode()));
            return h.getId();
        });
    }

    public long releaseHold(String tenant, String number, long holdId, String comment) {
        return runner.decide(tenant, Permission.HOLD, number, comment, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            PoHold h = holds.findByTenantIdAndId(ctx.tenantId(), holdId).filter(x -> x.getPoId().equals(po.getId()))
                    .orElseThrow(() -> new ApiException.NotFound("Hold", holdId));
            if (!h.active()) {
                throw new ApiException.Conflict("HOLD_ALREADY_RELEASED", "Hold " + holdId + " was released " + h.getReleasedAt());
            }
            h.setReleasedAt(ctx.now());
            h.setReleasedBy(OrderJournal.cut(ctx.who(), 200));
            h.touch(ctx.who(), ctx.now());
            holds.save(h);
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderHoldReleased", BusinessAudit.Operation.UPDATE, "orders.hold-released", comment,
                    Map.of("holdId", h.getId(), "holdType", h.getHoldType()));
            return h.getId();
        });
    }

    // ------------------------------------------------------------------ discrepancies

    public long resolveDiscrepancy(String tenant, long id, ResolveBody b) {
        PoReceiptDiscrepancy.Resolution to = OrderRules.parse(PoReceiptDiscrepancy.Resolution.class, b.resolution(), "resolution");
        if (to == PoReceiptDiscrepancy.Resolution.OPEN) {
            throw new ApiException.BadRequest("INVALID_VALUE", "resolution must be INVESTIGATING, RESOLVED or WAIVED");
        }
        if (to != PoReceiptDiscrepancy.Resolution.INVESTIGATING && (b.note() == null || b.note().isBlank())) {
            throw new ApiException.BusinessRule("NOTE_REQUIRED", "Say how the discrepancy was " + to.name().toLowerCase(Locale.ROOT));
        }
        return runner.decide(tenant, Permission.BUY, String.valueOf(id), b, ctx -> {
            PoReceiptDiscrepancy d = discrepancies.findByTenantIdAndId(ctx.tenantId(), id).orElseThrow(() -> new ApiException.NotFound("Discrepancy", id));
            if (d.getResolutionStatus() == PoReceiptDiscrepancy.Resolution.RESOLVED || d.getResolutionStatus() == PoReceiptDiscrepancy.Resolution.WAIVED) {
                throw new ApiException.Conflict("DISCREPANCY_CLOSED", "Discrepancy " + id + " is already " + d.getResolutionStatus());
            }
            PurchaseOrder po = orders.lockById(d.getPoId());
            d.setResolutionStatus(to);
            if (b.note() != null && !b.note().isBlank()) {
                d.setResolutionNote(b.note().trim());
            }
            d.touch(ctx.who(), ctx.now());
            discrepancies.save(d);
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderDiscrepancyUpdated", BusinessAudit.Operation.UPDATE, "orders.discrepancy", b.note(),
                    Map.of("discrepancyId", d.getId(), "type", d.getDiscrepancyType().name(), "resolution", to.name()));
            return d.getId();
        });
    }

    private PurchaseOrderLine line(CommandRunner.Ctx ctx, PurchaseOrder po, Integer number) {
        return lines.findByTenantIdAndPoIdAndLineNumber(ctx.tenantId(), po.getId(), number)
                .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_LINE", "lineNumber: " + po.getPoNumber() + " has no line " + number));
    }
}
