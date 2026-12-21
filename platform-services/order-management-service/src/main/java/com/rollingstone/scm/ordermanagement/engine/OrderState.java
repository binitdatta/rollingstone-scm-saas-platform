package com.rollingstone.scm.ordermanagement.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.ordermanagement.change.BusinessAudit;
import com.rollingstone.scm.ordermanagement.order.Backorder;
import com.rollingstone.scm.ordermanagement.order.FulfillmentLine;
import com.rollingstone.scm.ordermanagement.order.NetworkReservation;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderLine;

/**
 * Works out where each line and the order stand from what is recorded about them: reservations (what inventory holds
 * for the line), backorders, fulfillment lines (released to the warehouse, shipped) and cancellations. Called after
 * every change that may move a status, inside that change's transaction; writes history and an event when the order
 * status moved. Callers record their own event on the order BEFORE calling it (the outbox needs a new row version per
 * event of one aggregate).
 *
 * <p>Line: CANCELLED (all cancelled), SHIPPED (nothing open, something shipped), PARTIALLY_SHIPPED, ALLOCATING (a
 * reservation waits for inventory), RELEASED (everything open is with the warehouse), BACKORDERED (nothing held),
 * PARTIALLY_ALLOCATED (part held, part backordered), ALLOCATED.</p>
 *
 * <p>Order (DRAFT and CLOSED are set by their commands): CANCELLED, SHIPPED, PARTIALLY_SHIPPED, PLACED (waiting for
 * inventory), RELEASED, BACKORDERED, PARTIALLY_ALLOCATED, ALLOCATED - from its lines that are not cancelled.</p>
 */
@Component
public class OrderState {

    static final int SCALE = 6;

    /** One line's quantities in the line's own unit. */
    public record LineFigures(BigDecimal open, BigDecimal held, BigDecimal releasedOpen, BigDecimal backordered, boolean waiting,
                              boolean failed) {
    }

    private final OrderHeader.Repository orders;
    private final OrderLine.Repository lines;
    private final NetworkReservation.Repository reservations;
    private final Backorder.Repository backorders;
    private final FulfillmentLine.Repository fulfillmentLines;
    private final OrderJournal journal;

    public OrderState(OrderHeader.Repository orders, OrderLine.Repository lines, NetworkReservation.Repository reservations,
                      Backorder.Repository backorders, FulfillmentLine.Repository fulfillmentLines, OrderJournal journal) {
        this.orders = orders;
        this.lines = lines;
        this.reservations = reservations;
        this.backorders = backorders;
        this.fulfillmentLines = fulfillmentLines;
        this.journal = journal;
    }

    /** Base units -> the line's unit (CS24): 48 EA = 2 CS24. */
    public static BigDecimal toLineUnits(OrderLine l, BigDecimal base) {
        BigDecimal f = factor(l);
        return norm(base.divide(f, SCALE, RoundingMode.HALF_UP));
    }

    /** The line's unit -> base units (what inventory counts). */
    public static BigDecimal toBase(OrderLine l, BigDecimal qty) {
        return norm(qty.multiply(factor(l)).setScale(SCALE, RoundingMode.HALF_UP));
    }

    /** No trailing zeros, never an exponent: 100.000000 -> 100, not 1E+2 (JSON and DECIMAL columns stay plain). */
    static BigDecimal norm(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    static BigDecimal factor(OrderLine l) {
        return l.getBaseUnitsPerUom() == null || l.getBaseUnitsPerUom().signum() <= 0 ? BigDecimal.ONE : l.getBaseUnitsPerUom();
    }

    /** Still to deliver: ordered - cancelled - shipped. */
    public static BigDecimal open(OrderLine l) {
        return l.getOrderedQty().subtract(l.getCancelledQty()).subtract(l.getFulfilledQty());
    }

    /** What inventory still holds for a reservation (base units). */
    public static BigDecimal held(NetworkReservation r) {
        return r.getReservedQty().subtract(r.getReleasedQty()).subtract(r.getIssuedQty()).subtract(r.getTransferredQty());
    }

    /**
     * What of a reservation (line unit) is neither given back nor passed to the warehouse: reserved - released -
     * transferred - everything on (not cancelled) fulfillment lines, shipped included. Shipped stock stays "held" in
     * inventory until its ISSUE is confirmed, so it is counted through the fulfillment lines, never twice.
     */
    public static BigDecimal free(OrderLine l, NetworkReservation r, BigDecimal onFulfillmentLines) {
        BigDecimal base = r.getReservedQty().subtract(r.getReleasedQty()).subtract(r.getTransferredQty());
        return toLineUnits(l, base).subtract(onFulfillmentLines);
    }

    /** Line-unit quantity on (not cancelled) fulfillment lines, by reservation id. */
    public Map<Long, BigDecimal> onFulfillmentLines(String tenantId, long orderId) {
        Map<Long, BigDecimal> m = new HashMap<>();
        fulfillmentLines.findByTenantIdAndOrderIdOrderById(tenantId, orderId).stream()
                .filter(f -> f.getStatus() != FulfillmentLine.Status.CANCELLED && f.getReservationId() != null)
                .forEach(f -> m.merge(f.getReservationId(), f.getQuantity(), BigDecimal::add));
        return m;
    }

    /** The figures of every line of an order, by line id. */
    public Map<Long, LineFigures> figures(OrderHeader o, List<OrderLine> ls) {
        List<Long> ids = ls.stream().map(OrderLine::getId).toList();
        Map<Long, List<NetworkReservation>> res = new HashMap<>();
        reservations.findByTenantIdAndOrderLineIdInOrderById(o.getTenantId(), ids).forEach(r -> res.computeIfAbsent(r.getOrderLineId(), k -> new ArrayList<>()).add(r));
        Map<Long, BigDecimal> back = new HashMap<>();
        backorders.findByTenantIdAndOrderLineIdInOrderById(o.getTenantId(), ids).stream().filter(b -> b.getStatus() == Backorder.Status.OPEN)
                .forEach(b -> back.merge(b.getOrderLineId(), b.getQuantity(), BigDecimal::add));
        Map<Long, BigDecimal> released = new HashMap<>();
        fulfillmentLines.findByTenantIdAndOrderIdOrderById(o.getTenantId(), o.getId()).stream()
                .filter(f -> f.getStatus() != FulfillmentLine.Status.CANCELLED)
                .forEach(f -> released.merge(f.getOrderLineId(), f.getQuantity().subtract(f.getShippedQty()), BigDecimal::add));
        Map<Long, LineFigures> out = new LinkedHashMap<>();
        for (OrderLine l : ls) {
            BigDecimal heldBase = BigDecimal.ZERO;
            boolean waiting = false;
            boolean failed = false;
            for (NetworkReservation r : res.getOrDefault(l.getId(), List.of())) {
                heldBase = heldBase.add(held(r));
                waiting |= r.getStatus() == NetworkReservation.Status.PENDING;
                failed |= r.getStatus() == NetworkReservation.Status.FAILED;
            }
            out.put(l.getId(), new LineFigures(open(l), toLineUnits(l, heldBase), released.getOrDefault(l.getId(), BigDecimal.ZERO),
                    back.getOrDefault(l.getId(), BigDecimal.ZERO), waiting, failed));
        }
        return out;
    }

    /** Sets every line's status and the order's, recording the order's move (history + OrderStatusChanged event). */
    public void refresh(CommandRunner.Ctx ctx, OrderHeader o, String reason, String comment) {
        if (o.getStatus() == OrderHeader.Status.DRAFT || o.getStatus() == OrderHeader.Status.CLOSED) {
            return;
        }
        List<OrderLine> ls = lines.findByTenantIdAndOrderIdOrderByLineNumber(o.getTenantId(), o.getId());
        Map<Long, LineFigures> fig = figures(o, ls);
        for (OrderLine l : ls) {
            OrderLine.Status s = lineStatus(l, fig.get(l.getId()));
            if (s != l.getStatus()) {
                l.setStatus(s);
                l.touch(ctx.who(), ctx.now());
            }
        }
        OrderHeader.Status before = o.getStatus();
        OrderHeader.Status after = orderStatus(ls);
        if (after != before) {
            o.setStatus(after);
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            journal.orderStatus(ctx, o, before.name(), reason, comment);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("from", before.name());
            data.put("to", after.name());
            journal.event(ctx.tenantId(), "Order", o.getId(), o.version(), o.getOrderNumber(), "OrderStatusChanged",
                    BusinessAudit.Operation.UPDATE, "status", after.name(), comment, data);
        }
    }

    static OrderLine.Status lineStatus(OrderLine l, LineFigures f) {
        if (l.getCancelledQty().compareTo(l.getOrderedQty()) >= 0) {
            return OrderLine.Status.CANCELLED;
        }
        if (f.open().signum() <= 0) {
            return OrderLine.Status.SHIPPED;
        }
        if (l.getFulfilledQty().signum() > 0) {
            return OrderLine.Status.PARTIALLY_SHIPPED;
        }
        if (f.waiting()) {
            return OrderLine.Status.ALLOCATING;
        }
        if (f.releasedOpen().signum() > 0 && f.releasedOpen().compareTo(f.open()) >= 0) {
            return OrderLine.Status.RELEASED;
        }
        if (f.backordered().compareTo(f.open()) >= 0 || f.held().signum() == 0 && f.releasedOpen().signum() == 0) {
            return f.failed() ? OrderLine.Status.ALLOCATING : OrderLine.Status.BACKORDERED;
        }
        if (f.backordered().signum() > 0) {
            return OrderLine.Status.PARTIALLY_ALLOCATED;
        }
        return OrderLine.Status.ALLOCATED;
    }

    static OrderHeader.Status orderStatus(List<OrderLine> ls) {
        List<OrderLine.Status> live = ls.stream().map(OrderLine::getStatus).filter(s -> s != OrderLine.Status.CANCELLED).toList();
        if (live.isEmpty()) {
            return OrderHeader.Status.CANCELLED;
        }
        if (live.stream().allMatch(s -> s == OrderLine.Status.SHIPPED)) {
            return OrderHeader.Status.SHIPPED;
        }
        if (live.stream().anyMatch(EnumSet.of(OrderLine.Status.SHIPPED, OrderLine.Status.PARTIALLY_SHIPPED)::contains)) {
            return OrderHeader.Status.PARTIALLY_SHIPPED;
        }
        if (live.contains(OrderLine.Status.ALLOCATING)) {
            return OrderHeader.Status.PLACED;
        }
        if (live.stream().allMatch(s -> s == OrderLine.Status.RELEASED)) {
            return OrderHeader.Status.RELEASED;
        }
        if (live.stream().allMatch(s -> s == OrderLine.Status.BACKORDERED)) {
            return OrderHeader.Status.BACKORDERED;
        }
        if (live.stream().anyMatch(EnumSet.of(OrderLine.Status.BACKORDERED, OrderLine.Status.PARTIALLY_ALLOCATED)::contains)) {
            return OrderHeader.Status.PARTIALLY_ALLOCATED;
        }
        return OrderHeader.Status.ALLOCATED;
    }
}
