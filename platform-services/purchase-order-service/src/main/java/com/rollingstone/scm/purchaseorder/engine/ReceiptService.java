package com.rollingstone.scm.purchaseorder.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.purchaseorder.change.BusinessAudit;
import com.rollingstone.scm.purchaseorder.common.error.ApiException;
import com.rollingstone.scm.purchaseorder.common.security.Permission;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ReceiptBody;
import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.PurchaseOrderType;
import com.rollingstone.scm.purchaseorder.order.DeliverySchedule;
import com.rollingstone.scm.purchaseorder.order.PoAcknowledgment;
import com.rollingstone.scm.purchaseorder.order.PoReceiptDiscrepancy;
import com.rollingstone.scm.purchaseorder.order.PoReceiptEvent;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder.Status;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrderLine;

/**
 * Receipts against order lines, as receiving reports them (today a warehouse user or Postman; inbound-service once it
 * exists). Each report is identified by {@code receiptId} + {@code receiptLineRef}: the same report twice counts once.
 * <ul>
 *   <li>RECEIPT: up to net ordered + the line's over-receipt tolerance is fine. Beyond it the order type decides: refuse
 *       (OVER_RECEIPT_NOT_ALLOWED) or accept with an OVERAGE discrepancy for the buyer. A damaged quantity is received
 *       and opens a DAMAGE discrepancy (a claim on the supplier).</li>
 *   <li>REVERSAL (a receipt booked by mistake) and RETURN (goods sent back) take received quantity off again.</li>
 * </ul>
 * The schedule, the line and the order follow (PARTIALLY_RECEIVED, RECEIVED); receipts are never edited (V3 trigger).
 */
@Service
public class ReceiptService {

    private final CommandRunner runner;
    private final OrderJournal journal;
    private final PurchaseOrderType.Repository types;
    private final PurchaseOrderLine.Repository lines;
    private final DeliverySchedule.Repository schedules;
    private final PoAcknowledgment.Repository acks;
    private final PoReceiptEvent.Repository receipts;
    private final PoReceiptDiscrepancy.Repository discrepancies;

    public ReceiptService(CommandRunner runner, OrderJournal journal, PurchaseOrderType.Repository types, PurchaseOrderLine.Repository lines,
                          DeliverySchedule.Repository schedules, PoAcknowledgment.Repository acks, PoReceiptEvent.Repository receipts,
                          PoReceiptDiscrepancy.Repository discrepancies) {
        this.runner = runner;
        this.journal = journal;
        this.types = types;
        this.lines = lines;
        this.schedules = schedules;
        this.acks = acks;
        this.receipts = receipts;
        this.discrepancies = discrepancies;
    }

    /** Records one receipt report; the result id is the receipt event (a replay returns the first one). */
    public CommandRunner.Result record(String tenant, String number, ReceiptBody b, String key, String source) {
        return runner.runKeyed(tenant, Permission.RECEIVE, "po.receipt", key, source, number, b, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            byte[] receiptId = OrderViews.bytes(b.receiptId());
            PurchaseOrderLine line = lines.findByTenantIdAndPoIdAndLineNumber(ctx.tenantId(), po.getId(), b.lineNumber())
                    .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_LINE", "lineNumber: " + po.getPoNumber() + " has no line " + b.lineNumber()));
            PoReceiptEvent.Movement movement = b.movementType() == null ? PoReceiptEvent.Movement.RECEIPT
                    : OrderRules.parse(PoReceiptEvent.Movement.class, b.movementType(), "movementType");
            PoReceiptEvent earlier = receipts.findByTenantIdAndSourceEventIdAndReceiptLineRef(ctx.tenantId(), receiptId, b.receiptLineRef()).orElse(null);
            if (earlier != null) {
                boolean same = earlier.getPoId().equals(po.getId()) && earlier.getPoLineId().equals(line.getId())
                        && earlier.getMovementType() == movement && earlier.getQuantity().compareTo(b.quantity()) == 0;
                if (!same) {
                    throw new ApiException.BusinessRule("RECEIPT_REF_REUSED", "Receipt " + b.receiptId() + " line " + b.receiptLineRef()
                            + " was already reported with different content");
                }
                return new CommandRunner.Result(earlier.getId(), true);
            }
            checkOrder(po, movement);
            journal.requireNoHold(po, "receive against it");
            if (movement == PoReceiptEvent.Movement.RECEIPT
                    && (line.getStatus() == PurchaseOrderLine.Status.CANCELLED || line.getStatus() == PurchaseOrderLine.Status.CLOSED)) {
                throw new ApiException.BusinessRule("LINE_NOT_RECEIVABLE", "line " + line.getLineNumber() + " is " + line.getStatus());
            }
            if (!b.uomCode().equals(line.getUomCode())) {
                throw new ApiException.BusinessRule("RECEIPT_UNIT_MISMATCH", "line " + line.getLineNumber() + " is ordered in " + line.getUomCode()
                        + " (" + OrderRules.text(line.getBaseUnitsPerUom()) + " base units each); report the receipt in " + line.getUomCode());
            }
            BigDecimal q = b.quantity();
            BigDecimal damaged = OrderRules.nz(b.damagedQty());
            if (damaged.compareTo(q) > 0 || (damaged.signum() > 0 && movement != PoReceiptEvent.Movement.RECEIPT)) {
                throw new ApiException.BusinessRule("INVALID_DAMAGED_QTY", "damagedQty is part of a RECEIPT and cannot be more than its quantity");
            }
            List<DeliverySchedule> sched = schedules.findByTenantIdAndPoLineIdOrderByScheduleNumber(ctx.tenantId(), line.getId());
            DeliverySchedule chosen = choose(sched, b.scheduleNumber(), movement, line);
            PurchaseOrderType type = types.findById(po.getOrderTypeId()).orElseThrow();
            BigDecimal overage = BigDecimal.ZERO;
            Map<String, Object> data = new LinkedHashMap<>();
            if (movement == PoReceiptEvent.Movement.RECEIPT) {
                BigDecimal allowed = line.netOrdered().multiply(BigDecimal.ONE.add(line.getOverReceiptPct().movePointLeft(2)));
                BigDecimal after = line.getReceivedQty().add(q);
                if (after.compareTo(allowed) > 0) {
                    if (!type.isAllowOverReceipt()) {
                        throw new ApiException.BusinessRule("OVER_RECEIPT_NOT_ALLOWED", "line " + line.getLineNumber() + ": "
                                + OrderRules.text(line.getReceivedQty()) + " received + " + OrderRules.text(q) + " = " + OrderRules.text(after) + " "
                                + line.getUomCode() + " is more than the " + OrderRules.text(line.netOrdered()) + " ordered plus "
                                + OrderRules.text(line.getOverReceiptPct()) + " % (" + OrderRules.text(allowed) + "); order type " + type.getCode()
                                + " does not accept over-receipts");
                    }
                    overage = after.subtract(allowed.max(line.getReceivedQty()));
                }
                line.setReceivedQty(after);
                chosen.setReceivedQty(chosen.getReceivedQty().add(q));
                chosen.setStatus(OrderRules.scheduleStatus(chosen));
                chosen.touch(ctx.who(), ctx.now());
            } else {
                if (q.compareTo(line.getReceivedQty()) > 0) {
                    throw new ApiException.BusinessRule("RECEIPT_REVERSAL_TOO_LARGE", "line " + line.getLineNumber() + " has only "
                            + OrderRules.text(line.getReceivedQty()) + " " + line.getUomCode() + " received; " + OrderRules.text(q) + " cannot be "
                            + (movement == PoReceiptEvent.Movement.RETURN ? "returned" : "reversed"));
                }
                line.setReceivedQty(line.getReceivedQty().subtract(q));
                BigDecimal left = q;
                List<DeliverySchedule> order = new ArrayList<>();
                if (b.scheduleNumber() != null) {
                    order.add(chosen);
                }
                sched.stream().sorted(Comparator.comparing(DeliverySchedule::getScheduleNumber).reversed()).filter(s -> !order.contains(s)).forEach(order::add);
                for (DeliverySchedule s : order) {
                    BigDecimal take = left.min(s.getReceivedQty());
                    if (take.signum() > 0) {
                        s.setReceivedQty(s.getReceivedQty().subtract(take));
                        s.setStatus(OrderRules.scheduleStatus(s));
                        s.touch(ctx.who(), ctx.now());
                        left = left.subtract(take);
                    }
                }
            }
            line.setStatus(OrderRules.lineStatus(line));
            line.touch(ctx.who(), ctx.now());
            PoReceiptEvent ev = new PoReceiptEvent(ctx.tenantId(), po.getId(), line.getId(), chosen.getId(), receiptId, b.receiptLineRef(), movement, q,
                    b.uomCode(), b.occurredAt() == null ? ctx.now() : b.occurredAt());
            ev.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            receipts.saveAndFlush(ev);
            if (overage.signum() > 0) {
                discrepancy(ctx, po, line, ev, PoReceiptDiscrepancy.Type.OVERAGE, overage);
                data.put("overage", OrderRules.plain(overage));
            }
            if (damaged.signum() > 0) {
                discrepancy(ctx, po, line, ev, PoReceiptDiscrepancy.Type.DAMAGE, damaged);
                data.put("damaged", OrderRules.plain(damaged));
            }
            lines.flush();
            boolean acknowledged = acks.findByTenantIdAndPoIdOrderById(ctx.tenantId(), po.getId()).stream()
                    .anyMatch(a -> a.getAckStatus() == PoAcknowledgment.Status.ACCEPTED || a.getAckStatus() == PoAcknowledgment.Status.PARTIAL);
            Status before = po.getStatus();
            Status after = OrderRules.receivingStatus(lines.findByTenantIdAndPoIdOrderByLineNumber(ctx.tenantId(), po.getId()), acknowledged);
            if (after != before) {
                journal.status(ctx, po, after, movement.name());
            }
            journal.save(ctx, po);
            data.put("receiptId", b.receiptId().toString());
            data.put("receiptLineRef", b.receiptLineRef());
            data.put("lineNumber", line.getLineNumber());
            data.put("scheduleNumber", chosen.getScheduleNumber());
            data.put("facilityCode", chosen.getDestinationFacilityRef());
            data.put("itemCode", line.getItemRef());
            data.put("movementType", movement.name());
            data.put("quantity", OrderRules.plain(q));
            data.put("uomCode", b.uomCode());
            data.put("baseQuantity", OrderRules.plain(q.multiply(line.getBaseUnitsPerUom())));
            journal.event(ctx, po, "PurchaseOrderReceiptRecorded", BusinessAudit.Operation.UPDATE, "orders.receipt", null, data);
            if (after == Status.RECEIVED && before != Status.RECEIVED) {
                journal.event(ctx, po, "PurchaseOrderReceived", BusinessAudit.Operation.UPDATE, "orders.received", null, null);
            }
            return new CommandRunner.Result(ev.getId(), false);
        });
    }

    private static void checkOrder(PurchaseOrder po, PoReceiptEvent.Movement movement) {
        Status s = po.getStatus();
        if (s == Status.CLOSED || s == Status.CANCELLED) {
            throw new ApiException.Conflict("ORDER_NOT_RECEIVABLE", "Purchase order " + po.getPoNumber() + " is " + s);
        }
        boolean issued = OrderRules.WITH_SUPPLIER.contains(s) || s == Status.RECEIVED;
        if (!issued) {
            throw new ApiException.Conflict("ORDER_NOT_ISSUED", "Purchase order " + po.getPoNumber() + " is " + s
                    + "; goods can be received only once it is issued to the supplier");
        }
        if (movement != PoReceiptEvent.Movement.RECEIPT && s != Status.PARTIALLY_RECEIVED && s != Status.RECEIVED) {
            throw new ApiException.Conflict("NOTHING_RECEIVED", "Nothing was received on " + po.getPoNumber() + " yet");
        }
    }

    /** The schedule a report counts against: the one named, else the first still open (or the last, for an over-receipt). */
    private static DeliverySchedule choose(List<DeliverySchedule> sched, Integer number, PoReceiptEvent.Movement movement, PurchaseOrderLine line) {
        if (number != null) {
            return sched.stream().filter(s -> s.getScheduleNumber().equals(number)).findFirst()
                    .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_SCHEDULE", "line " + line.getLineNumber() + " has no schedule " + number));
        }
        if (movement == PoReceiptEvent.Movement.RECEIPT) {
            return sched.stream().filter(s -> s.openQty().signum() > 0).findFirst()
                    .orElseGet(() -> sched.stream().filter(s -> s.getStatus() != DeliverySchedule.Status.CANCELLED).reduce((a, c) -> c).orElse(sched.getLast()));
        }
        return sched.stream().filter(s -> s.getReceivedQty().signum() > 0).reduce((a, c) -> c).orElse(sched.getLast());
    }

    private void discrepancy(CommandRunner.Ctx ctx, PurchaseOrder po, PurchaseOrderLine line, PoReceiptEvent ev, PoReceiptDiscrepancy.Type type,
                             BigDecimal qty) {
        PoReceiptDiscrepancy d = new PoReceiptDiscrepancy(ctx.tenantId(), po.getId(), line.getId(), ev.getId(), type, qty);
        d.setResolutionStatus(PoReceiptDiscrepancy.Resolution.OPEN);
        d.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        discrepancies.save(d);
    }
}
