package com.rollingstone.scm.ordermanagement.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.ordermanagement.change.BusinessAudit;
import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.common.security.Permission;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.ShipBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.ShipLineBody;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.order.Backorder;
import com.rollingstone.scm.ordermanagement.order.FulfillmentDispatch;
import com.rollingstone.scm.ordermanagement.order.FulfillmentEvent;
import com.rollingstone.scm.ordermanagement.order.FulfillmentLine;
import com.rollingstone.scm.ordermanagement.order.FulfillmentOrder;
import com.rollingstone.scm.ordermanagement.order.InventoryCommand;
import com.rollingstone.scm.ordermanagement.order.NetworkReservation;
import com.rollingstone.scm.ordermanagement.order.OrderDeliveryGroup;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderHold;
import com.rollingstone.scm.ordermanagement.order.OrderLine;

/**
 * From reserved stock to the warehouse and out of it.
 *
 * <ul>
 *   <li><b>release</b>: what inventory holds for the order and is not yet with the warehouse becomes one fulfillment
 *       order per delivery group (its ship-from facility), with a hand-off row for warehouse-outbound (WAITING until
 *       that service exists) and a FulfillmentReleased event. Not while a hold is active or commands are in flight.</li>
 *   <li><b>ship</b> (stand-in for warehouse-outbound): a warehouse user confirms what left the building; the order
 *       lines count it as fulfilled at once and ISSUE commands take the stock off hand in inventory.</li>
 *   <li><b>reallocate</b>: open backorders are asked of inventory again (new reservations).</li>
 * </ul>
 */
@Service
public class FulfillmentService {

    public static final String OUTBOUND = "WAREHOUSE_OUTBOUND";

    private final CommandRunner runner;
    private final BodyCheck check;
    private final OrderService orderService;
    private final OrderJournal journal;
    private final OrderState state;
    private final CommandLog log;
    private final InventoryDispatcher dispatcher;
    private final OrderHeader.Repository orders;
    private final OrderLine.Repository lines;
    private final OrderHold.Repository holds;
    private final NetworkReservation.Repository reservations;
    private final Backorder.Repository backorders;
    private final InventoryCommand.Repository commands;
    private final FulfillmentOrder.Repository fulfillments;
    private final FulfillmentLine.Repository fulfillmentLines;
    private final FulfillmentDispatch.Repository dispatches;
    private final FulfillmentEvent.Repository events;

    public FulfillmentService(CommandRunner runner, BodyCheck check, OrderService orderService, OrderJournal journal, OrderState state, CommandLog log,
                              InventoryDispatcher dispatcher, OrderHeader.Repository orders, OrderLine.Repository lines,
                              OrderHold.Repository holds, NetworkReservation.Repository reservations, Backorder.Repository backorders,
                              InventoryCommand.Repository commands, FulfillmentOrder.Repository fulfillments,
                              FulfillmentLine.Repository fulfillmentLines, FulfillmentDispatch.Repository dispatches,
                              FulfillmentEvent.Repository events) {
        this.runner = runner;
        this.check = check;
        this.orderService = orderService;
        this.journal = journal;
        this.state = state;
        this.log = log;
        this.dispatcher = dispatcher;
        this.orders = orders;
        this.lines = lines;
        this.holds = holds;
        this.reservations = reservations;
        this.backorders = backorders;
        this.commands = commands;
        this.fulfillments = fulfillments;
        this.fulfillmentLines = fulfillmentLines;
        this.dispatches = dispatches;
        this.events = events;
    }

    // ------------------------------------------------------------------ release

    /** Release everything held and not yet with the warehouse; returns the fulfillment order ids made. */
    public List<Long> release(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.MANAGE, number, comment, ctx -> {
            OrderHeader o = orderService.lock(ctx.tenantId(), number);
            OrderService.requireLive(o);
            List<String> active = holds.findByTenantIdAndOrderIdOrderById(ctx.tenantId(), o.getId()).stream()
                    .filter(h -> h.getStatus() == OrderHold.Status.ACTIVE).map(OrderHold::getHoldType).toList();
            if (!active.isEmpty()) {
                throw new ApiException.BusinessRule("ORDER_ON_HOLD", "Order " + number + " has active holds " + active + "; release them first");
            }
            if (!commands.findByTenantIdAndOrderIdAndStatus(ctx.tenantId(), o.getId(), InventoryCommand.Status.PENDING).isEmpty()) {
                throw new ApiException.Conflict("COMMANDS_PENDING", "Order " + number + " still waits for inventory to answer; release it once that is settled");
            }
            List<OrderLine> ls = lines.findByTenantIdAndOrderIdOrderByLineNumber(ctx.tenantId(), o.getId());
            Map<Long, OrderLine> lineById = new HashMap<>();
            ls.forEach(l -> lineById.put(l.getId(), l));
            Map<Long, BigDecimal> passed = state.onFulfillmentLines(ctx.tenantId(), o.getId());
            // what each line still needs from the warehouse: open (not shipped, not cancelled) - already with it, unshipped
            Map<Long, BigDecimal> needed = new HashMap<>();
            ls.forEach(l -> needed.put(l.getId(), OrderState.open(l)));
            fulfillmentLines.findByTenantIdAndOrderIdOrderById(ctx.tenantId(), o.getId()).stream()
                    .filter(f -> f.getStatus() != FulfillmentLine.Status.CANCELLED)
                    .forEach(f -> needed.merge(f.getOrderLineId(), f.getQuantity().subtract(f.getShippedQty()).negate(), BigDecimal::add));
            Map<Long, OrderDeliveryGroup> gs = orderService.groupsById(o);
            Map<Long, List<Object[]>> byGroup = new LinkedHashMap<>();
            for (NetworkReservation r : reservations.findByTenantIdAndOrderLineIdInOrderById(ctx.tenantId(), lineById.keySet())) {
                OrderLine l = lineById.get(r.getOrderLineId());
                BigDecimal free = OrderState.free(l, r, passed.getOrDefault(r.getId(), BigDecimal.ZERO));
                BigDecimal take = free.min(needed.get(l.getId()));
                if (take.signum() > 0) {
                    needed.merge(l.getId(), take.negate(), BigDecimal::add);
                    byGroup.computeIfAbsent(r.getGroupId(), k -> new ArrayList<>()).add(new Object[]{r, l, take});
                }
            }
            if (byGroup.isEmpty()) {
                throw new ApiException.BusinessRule("NOTHING_TO_RELEASE", "Order " + number + " has no reserved stock that is not already with the warehouse");
            }
            List<Long> made = new ArrayList<>();
            long seq = fulfillments.countByTenantIdAndOrderId(ctx.tenantId(), o.getId());
            for (Map.Entry<Long, List<Object[]>> e : byGroup.entrySet()) {
                OrderDeliveryGroup g = gs.get(e.getKey());
                String fn = fulfillmentNumber(o, ++seq);
                FulfillmentOrder f = new FulfillmentOrder(ctx.tenantId(), o.getId(), fn, g.getShipFromFacilityRef(), g.getFulfillmentMethod(), g.getId());
                f.setStatus(FulfillmentOrder.Status.RELEASED);
                f.setReleaseAt(ctx.now());
                f.setPromiseAt(g.getRequestedEnd());
                f.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                fulfillments.saveAndFlush(f);
                List<Map<String, Object>> lv = new ArrayList<>();
                for (Object[] x : e.getValue()) {
                    NetworkReservation r = (NetworkReservation) x[0];
                    OrderLine l = (OrderLine) x[1];
                    BigDecimal q = (BigDecimal) x[2];
                    FulfillmentLine fl = new FulfillmentLine(ctx.tenantId(), o.getId(), f.getId(), l.getId(), r.getId());
                    fl.setQuantity(q);
                    fl.setShippedQty(BigDecimal.ZERO);
                    fl.setStatus(FulfillmentLine.Status.OPEN);
                    fl.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                    fulfillmentLines.saveAndFlush(fl);
                    fulfillmentEvent(ctx, f, fl, UUID.randomUUID(), "RELEASED", q);
                    lv.add(Map.of("lineNumber", l.getLineNumber(), "itemCode", l.getItemRef(), "quantity", OrderJournal.plain(q),
                            "uomCode", l.getUomCode(), "baseQuantity", OrderJournal.plain(OrderState.toBase(l, q)), "allocationKey", r.getReservationKey()));
                }
                UUID handoff = UUID.randomUUID();
                FulfillmentDispatch d = new FulfillmentDispatch(ctx.tenantId(), f.getId(), OrderJournal.bytes(handoff), OUTBOUND);
                d.setStatus("WAITING");
                d.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                dispatches.save(d);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("orderNumber", number);
                data.put("fulfillmentNumber", fn);
                data.put("facilityCode", f.getFacilityRef());
                data.put("fulfillmentMethod", f.getFulfillmentMethod());
                data.put("serviceLevel", g.getServiceLevel());
                data.put("commandId", handoff.toString());
                data.put("lines", lv);
                journal.event(ctx.tenantId(), "FulfillmentOrder", f.getId(), f.version(), fn, "FulfillmentReleased", BusinessAudit.Operation.CREATE,
                        "release", f.getStatus().name(), comment, data);
                made.add(f.getId());
            }
            state.refresh(ctx, o, "RELEASED", comment);
            return made;
        });
    }

    // ------------------------------------------------------------------ ship (stand-in)

    /**
     * What left the building for a fulfillment order (stand-in for warehouse-outbound). Idempotency-Key: a retried
     * confirmation is counted once. The order lines count it as fulfilled; ISSUE commands follow to inventory.
     */
    public CommandRunner.Result ship(String tenant, String fulfillmentNumber, ShipBody b, String key, String source) {
        check.valid(b);
        CommandRunner.Result r = runner.run(tenant, Permission.SHIP, "fulfillment.ship:" + fulfillmentNumber, key, source, fulfillmentNumber, b, ctx -> {
            FulfillmentOrder f0 = fulfillments.findByTenantIdAndFulfillmentNumber(ctx.tenantId(), fulfillmentNumber)
                    .orElseThrow(() -> new ApiException.NotFound("Fulfillment order", fulfillmentNumber));
            OrderHeader o = orders.lockById(f0.getOrderId());
            FulfillmentOrder f = fulfillments.lockById(f0.getId());
            if (f.getStatus() != FulfillmentOrder.Status.RELEASED && f.getStatus() != FulfillmentOrder.Status.PARTIALLY_SHIPPED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Fulfillment order " + fulfillmentNumber + " is " + f.getStatus());
            }
            List<FulfillmentLine> fls = fulfillmentLines.findByTenantIdAndFulfillmentIdOrderById(ctx.tenantId(), f.getId());
            Map<Integer, List<FulfillmentLine>> byLineNumber = new LinkedHashMap<>();
            Map<Long, OrderLine> lineById = new HashMap<>();
            for (FulfillmentLine fl : fls) {
                OrderLine l = lines.lockById(fl.getOrderLineId());
                lineById.put(l.getId(), l);
                byLineNumber.computeIfAbsent(l.getLineNumber(), k -> new ArrayList<>()).add(fl);
            }
            Map<FulfillmentLine, BigDecimal> take = new LinkedHashMap<>();
            if (b.lines() == null || b.lines().isEmpty()) {
                fls.forEach(fl -> take.put(fl, fl.getQuantity().subtract(fl.getShippedQty())));
            } else {
                for (ShipLineBody s : b.lines()) {
                    List<FulfillmentLine> mine = byLineNumber.get(s.lineNumber());
                    if (mine == null) {
                        throw new ApiException.BusinessRule("UNKNOWN_LINE", "lines: fulfillment order " + fulfillmentNumber + " has no order line " + s.lineNumber());
                    }
                    BigDecimal open = mine.stream().map(x -> x.getQuantity().subtract(x.getShippedQty())).reduce(BigDecimal.ZERO, BigDecimal::add);
                    BigDecimal want = s.quantity() == null ? open : s.quantity();
                    if (want.compareTo(open) > 0) {
                        throw new ApiException.BusinessRule("SHIP_MORE_THAN_RELEASED", "lines: only " + OrderJournal.plain(open) + " of line "
                                + s.lineNumber() + " is released and not yet shipped");
                    }
                    for (FulfillmentLine fl : mine) {
                        BigDecimal q = fl.getQuantity().subtract(fl.getShippedQty()).min(want);
                        if (q.signum() > 0) {
                            take.merge(fl, q, BigDecimal::add);
                            want = want.subtract(q);
                        }
                    }
                }
            }
            take.values().removeIf(q -> q.signum() <= 0);
            if (take.isEmpty()) {
                throw new ApiException.BusinessRule("NOTHING_TO_SHIP", "Fulfillment order " + fulfillmentNumber + " has nothing open");
            }
            List<Map<String, Object>> lv = new ArrayList<>();
            for (Map.Entry<FulfillmentLine, BigDecimal> e : take.entrySet()) {
                FulfillmentLine fl = e.getKey();
                BigDecimal q = e.getValue();
                OrderLine l = lineById.get(fl.getOrderLineId());
                fl.setShippedQty(fl.getShippedQty().add(q));
                fl.setStatus(fl.getShippedQty().compareTo(fl.getQuantity()) >= 0 ? FulfillmentLine.Status.SHIPPED : FulfillmentLine.Status.PARTIALLY_SHIPPED);
                fl.touch(ctx.who(), ctx.now());
                l.setFulfilledQty(l.getFulfilledQty().add(q));
                l.touch(ctx.who(), ctx.now());
                NetworkReservation res = reservations.findByTenantIdAndId(ctx.tenantId(), fl.getReservationId()).orElseThrow();
                InventoryCommand c = log.issue(ctx, o, res, fl.getId(), OrderState.toBase(l, q));
                fulfillmentEvent(ctx, f, fl, OrderJournal.uuid(c.getCommandId()), "SHIPPED", q);
                lv.add(Map.of("lineNumber", l.getLineNumber(), "itemCode", l.getItemRef(), "quantity", OrderJournal.plain(q), "uomCode", l.getUomCode()));
            }
            fulfillmentLines.flush();
            lines.flush();
            boolean all = fls.stream().allMatch(x -> x.getShippedQty().compareTo(x.getQuantity()) >= 0 || x.getStatus() == FulfillmentLine.Status.CANCELLED);
            f.setStatus(all ? FulfillmentOrder.Status.SHIPPED : FulfillmentOrder.Status.PARTIALLY_SHIPPED);
            f.touch(ctx.who(), ctx.now());
            fulfillments.saveAndFlush(f);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("orderNumber", o.getOrderNumber());
            data.put("fulfillmentNumber", fulfillmentNumber);
            data.put("facilityCode", f.getFacilityRef());
            data.put("trackingNumber", b.trackingNumber());
            data.put("lines", lv);
            journal.event(ctx.tenantId(), "FulfillmentOrder", f.getId(), f.version(), fulfillmentNumber, "FulfillmentShipped",
                    BusinessAudit.Operation.UPDATE, "ship", f.getStatus().name(), null, data);
            state.refresh(ctx, o, "SHIPPED", null);
            return f.getId();
        });
        if (!r.replayed()) {
            fulfillments.findById(r.id()).ifPresent(f -> dispatcher.sendOrder(f.getOrderId()));
        }
        return r;
    }

    // ------------------------------------------------------------------ backorders

    /** Ask inventory again for every open backorder of the order (new reservations); returns how many. */
    public int reallocate(String tenant, String number) {
        long[] orderId = new long[1];
        int n = runner.decide(tenant, Permission.MANAGE, number, number, ctx -> {
            OrderHeader o = orderService.lock(ctx.tenantId(), number);
            OrderService.requireLive(o);
            orderId[0] = o.getId();
            List<OrderLine> ls = lines.findByTenantIdAndOrderIdOrderByLineNumber(ctx.tenantId(), o.getId());
            Map<Long, OrderLine> lineById = new HashMap<>();
            ls.forEach(l -> lineById.put(l.getId(), l));
            Map<Long, OrderDeliveryGroup> gs = orderService.groupsById(o);
            List<Backorder> open = backorders.findByTenantIdAndOrderLineIdInOrderById(ctx.tenantId(), lineById.keySet()).stream()
                    .filter(x -> x.getStatus() == Backorder.Status.OPEN).toList();
            if (open.isEmpty()) {
                throw new ApiException.BusinessRule("NOTHING_BACKORDERED", "Order " + number + " has no open backorders");
            }
            for (Backorder bo : open) {
                OrderLine l = lineById.get(bo.getOrderLineId());
                log.allocate(ctx, o, l, gs.get(bo.getGroupId()), bo.getQuantity());
                bo.setStatus(Backorder.Status.ALLOCATED);
                bo.touch(ctx.who(), ctx.now());
            }
            backorders.flush();
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            journal.event(ctx.tenantId(), "Order", o.getId(), o.version(), number, "BackordersReallocated", BusinessAudit.Operation.UPDATE,
                    "reallocate", o.getStatus().name(), null, Map.of("backorders", open.size()));
            state.refresh(ctx, o, "REALLOCATING", null);
            return open.size();
        });
        dispatcher.sendOrder(orderId[0]);
        return n;
    }

    // ------------------------------------------------------------------ helpers

    private void fulfillmentEvent(CommandRunner.Ctx ctx, FulfillmentOrder f, FulfillmentLine fl, UUID id, String type, BigDecimal q) {
        FulfillmentEvent e = new FulfillmentEvent(ctx.tenantId(), f.getId(), fl.getId(), OrderJournal.bytes(id), type, q, ctx.now());
        e.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        events.save(e);
    }

    /** SO-261221-7K3QF2-F1: the order number and a sequence, at most 64 characters. */
    static String fulfillmentNumber(OrderHeader o, long seq) {
        String suffix = "-F" + seq;
        String base = o.getOrderNumber();
        return (base.length() + suffix.length() > 64 ? base.substring(0, 64 - suffix.length()) : base) + suffix;
    }
}
