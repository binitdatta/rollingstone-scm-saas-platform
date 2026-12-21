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
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.SalesChannel;
import com.rollingstone.scm.ordermanagement.order.Backorder;
import com.rollingstone.scm.ordermanagement.order.FulfillmentDispatch;
import com.rollingstone.scm.ordermanagement.order.FulfillmentEvent;
import com.rollingstone.scm.ordermanagement.order.FulfillmentLine;
import com.rollingstone.scm.ordermanagement.order.FulfillmentOrder;
import com.rollingstone.scm.ordermanagement.order.InventoryCommand;
import com.rollingstone.scm.ordermanagement.order.NetworkReservation;
import com.rollingstone.scm.ordermanagement.order.OrderDeliveryGroup;
import com.rollingstone.scm.ordermanagement.order.OrderAddress;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderHold;
import com.rollingstone.scm.ordermanagement.order.OrderLine;

/**
 * From reserved stock to the warehouse and out of it.
 *
 * <ul>
 *   <li><b>release</b>: what inventory holds for the order and is not yet with the warehouse becomes one fulfillment
 *       order per delivery group (its ship-from facility), with a hand-off row for warehouse-outbound (WAITING until it
 *       answers OutboundAccepted) and a FulfillmentReleased event carrying what the warehouse needs (owner, customer,
 *       ship-to, lines in the order's and the base unit, allocation keys). Not while a hold is active or commands are
 *       in flight. Picks, short picks and shipments come back from warehouse-outbound ({@link OutboundEvents}).</li>
 *   <li><b>resend hand-off</b>: FulfillmentReleased again for a hand-off still WAITING (warehouse-outbound was down
 *       or skipped it); the same command id, so the warehouse accepts it once.</li>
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
    private final SalesChannel.Repository channels;
    private final OrderAddress.Repository addresses;

    public FulfillmentService(CommandRunner runner, BodyCheck check, OrderService orderService, OrderJournal journal, OrderState state, CommandLog log,
                              InventoryDispatcher dispatcher, OrderHeader.Repository orders, OrderLine.Repository lines,
                              OrderHold.Repository holds, NetworkReservation.Repository reservations, Backorder.Repository backorders,
                              InventoryCommand.Repository commands, FulfillmentOrder.Repository fulfillments,
                              FulfillmentLine.Repository fulfillmentLines, FulfillmentDispatch.Repository dispatches,
                              FulfillmentEvent.Repository events, SalesChannel.Repository channels, OrderAddress.Repository addresses) {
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
        this.channels = channels;
        this.addresses = addresses;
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
                    lv.add(releasedLine(l, r, q));
                }
                UUID handoff = UUID.randomUUID();
                FulfillmentDispatch d = new FulfillmentDispatch(ctx.tenantId(), f.getId(), OrderJournal.bytes(handoff), OUTBOUND);
                d.setStatus("WAITING");
                d.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                dispatches.save(d);
                Map<String, Object> data = releasedData(o, f, g, handoff, lv);
                journal.event(ctx.tenantId(), "FulfillmentOrder", f.getId(), f.version(), fn, "FulfillmentReleased", BusinessAudit.Operation.CREATE,
                        "release", f.getStatus().name(), comment, data);
                made.add(f.getId());
            }
            state.refresh(ctx, o, "RELEASED", comment);
            return made;
        });
    }

    // ------------------------------------------------------------------ resend hand-off

    /**
     * FulfillmentReleased once more for a fulfillment order whose hand-off is still WAITING (warehouse-outbound was not
     * running, or skipped the event). Same command id: the warehouse accepts it once and answers again.
     */
    public long resendHandoff(String tenant, String fulfillmentNumber) {
        return runner.decide(tenant, Permission.MANAGE, fulfillmentNumber, fulfillmentNumber, ctx -> {
            FulfillmentOrder f0 = fulfillments.findByTenantIdAndFulfillmentNumber(ctx.tenantId(), fulfillmentNumber)
                    .orElseThrow(() -> new ApiException.NotFound("Fulfillment order", fulfillmentNumber));
            OrderHeader o = orders.lockById(f0.getOrderId());
            FulfillmentOrder f = fulfillments.lockById(f0.getId());
            FulfillmentDispatch d = dispatches.findByTenantIdAndFulfillmentIdOrderById(ctx.tenantId(), f.getId()).stream()
                    .filter(x -> "WAITING".equals(x.getStatus())).findFirst()
                    .orElseThrow(() -> new ApiException.Conflict("NOT_WAITING", "The hand-off of " + fulfillmentNumber
                            + " is not waiting: warehouse-outbound has accepted it already"));
            if (f.getStatus() != FulfillmentOrder.Status.RELEASED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Fulfillment order " + fulfillmentNumber + " is " + f.getStatus());
            }
            OrderDeliveryGroup g = orderService.groupsById(o).get(f.getGroupId());
            List<Map<String, Object>> lv = new ArrayList<>();
            for (FulfillmentLine fl : fulfillmentLines.findByTenantIdAndFulfillmentIdOrderById(ctx.tenantId(), f.getId())) {
                if (fl.getStatus() == FulfillmentLine.Status.CANCELLED) {
                    continue;
                }
                OrderLine l = lines.findByTenantIdAndId(ctx.tenantId(), fl.getOrderLineId()).orElseThrow();
                NetworkReservation r = reservations.findById(fl.getReservationId()).orElseThrow();
                lv.add(releasedLine(l, r, fl.getQuantity()));
            }
            f.touch(ctx.who(), ctx.now());
            fulfillments.saveAndFlush(f); // a new row version: the event is unique
            d.touch(ctx.who(), ctx.now());
            Map<String, Object> data = releasedData(o, f, g, OrderJournal.uuid(d.getCommandId()), lv);
            data.put("resent", true);
            journal.event(ctx.tenantId(), "FulfillmentOrder", f.getId(), f.version(), fulfillmentNumber, "FulfillmentReleased",
                    BusinessAudit.Operation.UPDATE, "handoff.resend", f.getStatus().name(), null, data);
            return f.getId();
        });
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

    /** One line of FulfillmentReleased: the order line, its unit and base unit, and the allocation key holding its stock. */
    static Map<String, Object> releasedLine(OrderLine l, NetworkReservation r, BigDecimal q) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lineNumber", l.getLineNumber());
        m.put("itemCode", l.getItemRef());
        m.put("quantity", OrderJournal.plain(q));
        m.put("uomCode", l.getUomCode());
        m.put("baseQuantity", OrderJournal.plain(OrderState.toBase(l, q)));
        m.put("baseUomCode", l.getBaseUomCode() == null ? r.getBaseUomCode() : l.getBaseUomCode());
        m.put("baseUnitsPerUom", OrderJournal.plain(OrderState.factor(l)));
        m.put("allocationKey", r.getReservationKey());
        return m;
    }

    /** What warehouse-outbound needs to make an outbound order: who owns the stock, who gets it, where, by when. */
    private Map<String, Object> releasedData(OrderHeader o, FulfillmentOrder f, OrderDeliveryGroup g, UUID handoff, List<Map<String, Object>> lv) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNumber", o.getOrderNumber());
        data.put("fulfillmentNumber", f.getFulfillmentNumber());
        data.put("facilityCode", f.getFacilityRef());
        data.put("ownerCode", o.getOrganizationRef());
        data.put("customerCode", o.getCustomerRef());
        data.put("channelCode", channels.findById(o.getChannelId()).map(SalesChannel::getCode).orElse(null));
        data.put("fulfillmentMethod", f.getFulfillmentMethod());
        data.put("serviceLevel", g == null ? null : g.getServiceLevel());
        java.time.Instant promise = f.getPromiseAt() != null ? f.getPromiseAt() : g == null ? null : g.getRequestedEnd();
        data.put("promiseAt", promise == null ? null : promise.toString());
        data.put("commandId", handoff.toString());
        addresses.findByTenantIdAndOrderIdOrderById(o.getTenantId(), o.getId()).stream()
                .filter(a -> "SHIP_TO".equals(a.getAddressRole())).findFirst().ifPresent(a -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", a.getName());
                    m.put("line1", a.getLine1());
                    m.put("line2", a.getLine2());
                    m.put("city", a.getCity());
                    m.put("subdivision", a.getSubdivision());
                    m.put("postalCode", a.getPostalCode());
                    m.put("countryCode", a.getCountryCode());
                    data.put("shipTo", m);
                });
        data.put("lines", lv);
        return data;
    }

    /** SO-261221-7K3QF2-F1: the order number and a sequence, at most 64 characters. */
    static String fulfillmentNumber(OrderHeader o, long seq) {
        String suffix = "-F" + seq;
        String base = o.getOrderNumber();
        return (base.length() + suffix.length() > 64 ? base.substring(0, 64 - suffix.length()) : base) + suffix;
    }
}
