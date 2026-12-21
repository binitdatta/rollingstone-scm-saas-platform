package com.rollingstone.scm.ordermanagement.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.ordermanagement.change.BusinessAudit;
import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.common.json.JsonSupport;
import com.rollingstone.scm.ordermanagement.common.security.Permission;
import com.rollingstone.scm.ordermanagement.common.web.ETags;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.CancelLineBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.HoldBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.OrderBody;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.order.Backorder;
import com.rollingstone.scm.ordermanagement.order.InventoryCommand;
import com.rollingstone.scm.ordermanagement.order.NetworkReservation;
import com.rollingstone.scm.ordermanagement.order.OrderCancellation;
import com.rollingstone.scm.ordermanagement.order.OrderDeliveryGroup;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderHold;
import com.rollingstone.scm.ordermanagement.order.OrderLine;
import com.rollingstone.scm.ordermanagement.order.OrderLineDelivery;
import com.rollingstone.scm.ordermanagement.order.OrderRevision;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices;
import com.rollingstone.scm.ordermanagement.tenant.TenantContext;

/**
 * The life of a customer order up to the warehouse.
 *
 * <pre>
 * DRAFT --place--> PLACED (ALLOCATE commands sent) --inventory answers--> ALLOCATED / PARTIALLY_ALLOCATED / BACKORDERED
 *   \--cancel--> CANCELLED                      ... RELEASED --ship--> PARTIALLY_SHIPPED / SHIPPED --close--> CLOSED
 * </pre>
 *
 * Placing asks customer-master-service whether the account may order: a credit problem puts the order on a CREDIT
 * hold, any other blocker refuses it. Every placed line gets one reservation per delivery group; what inventory
 * cannot reserve becomes a backorder. Cancelling a placed line gives its stock back (RELEASE). Holds block release.
 */
@Service
public class OrderService {

    private final CommandRunner runner;
    private final BodyCheck check;
    private final TenantContext tenants;
    private final OrderBuilder builder;
    private final OrderJournal journal;
    private final OrderState state;
    private final CommandLog log;
    private final InventoryDispatcher dispatcher;
    private final RemoteServices remote;
    private final Numbers numbers;
    private final JsonSupport json;
    private final OrderHeader.Repository orders;
    private final OrderLine.Repository lines;
    private final OrderDeliveryGroup.Repository groups;
    private final OrderLineDelivery.Repository deliveries;
    private final OrderRevision.Repository revisions;
    private final OrderHold.Repository holds;
    private final OrderCancellation.Repository cancellations;
    private final NetworkReservation.Repository reservations;
    private final Backorder.Repository backorders;
    private final InventoryCommand.Repository commands;

    public OrderService(CommandRunner runner, BodyCheck check, TenantContext tenants, OrderBuilder builder, OrderJournal journal, OrderState state,
                        CommandLog log, InventoryDispatcher dispatcher, RemoteServices remote, Numbers numbers, JsonSupport json,
                        OrderHeader.Repository orders, OrderLine.Repository lines, OrderDeliveryGroup.Repository groups,
                        OrderLineDelivery.Repository deliveries, OrderRevision.Repository revisions, OrderHold.Repository holds,
                        OrderCancellation.Repository cancellations, NetworkReservation.Repository reservations,
                        Backorder.Repository backorders, InventoryCommand.Repository commands) {
        this.runner = runner;
        this.check = check;
        this.tenants = tenants;
        this.builder = builder;
        this.journal = journal;
        this.state = state;
        this.log = log;
        this.dispatcher = dispatcher;
        this.remote = remote;
        this.numbers = numbers;
        this.json = json;
        this.orders = orders;
        this.lines = lines;
        this.groups = groups;
        this.deliveries = deliveries;
        this.revisions = revisions;
        this.holds = holds;
        this.cancellations = cancellations;
        this.reservations = reservations;
        this.backorders = backorders;
        this.commands = commands;
    }

    // ------------------------------------------------------------------ drafts

    /** A draft order. Idempotency-Key: a retry returns the first order. */
    public CommandRunner.Result create(String tenant, OrderBody b, String key, String source) {
        check.valid(b);
        String tenantId = tenants.operate(tenant, Permission.TAKE_ORDER).tenantId();
        OrderBuilder.Plan p = builder.plan(tenantId, b);
        String number = b.orderNumber() == null || b.orderNumber().isBlank() ? null : b.orderNumber().trim();
        return runner.run(tenant, Permission.TAKE_ORDER, "order.create", key, source, number, b, ctx -> {
            String n = number != null ? number : numbers.next("SO");
            if (orders.existsByTenantIdAndOrderNumber(ctx.tenantId(), n)) {
                throw new ApiException.Conflict("ORDER_NUMBER_EXISTS", "orderNumber: order " + n + " already exists");
            }
            OrderHeader o = new OrderHeader(ctx.tenantId(), n);
            builder.header(o, p, b);
            o.setStatus(OrderHeader.Status.DRAFT);
            o.setPlacedAt(ctx.now());
            o.setRevision(0);
            o.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            builder.children(ctx, o, p, b);
            journal.orderStatus(ctx, o, null, OrderHeader.Status.DRAFT.name(), null);
            journal.event(ctx.tenantId(), "Order", o.getId(), o.version(), n, "OrderCreated", BusinessAudit.Operation.CREATE, "create",
                    o.getStatus().name(), null, summary(o, p.lines().size()));
            return o.getId();
        });
    }

    /** Replace a DRAFT's content (If-Match). Placed orders change only through their commands. */
    public long update(String tenant, String number, OrderBody b, String ifMatch) {
        long expected = ETags.requireVersion(ifMatch);
        check.valid(b);
        String tenantId = tenants.operate(tenant, Permission.TAKE_ORDER).tenantId();
        OrderBuilder.Plan p = builder.plan(tenantId, b);
        return runner.decide(tenant, Permission.TAKE_ORDER, number, b, ctx -> {
            OrderHeader o = lock(ctx.tenantId(), number);
            ETags.check("Order " + number, expected, o.version());
            requireStatus(o, OrderHeader.Status.DRAFT, "changed (place it, or cancel lines with their own command)");
            if (b.orderNumber() != null && !b.orderNumber().isBlank() && !b.orderNumber().trim().equals(o.getOrderNumber())) {
                throw new ApiException.BusinessRule("ORDER_NUMBER_IMMUTABLE", "orderNumber cannot change");
            }
            builder.clear(o);
            builder.header(o, p, b);
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            builder.children(ctx, o, p, b);
            journal.event(ctx.tenantId(), "Order", o.getId(), o.version(), number, "OrderChanged", BusinessAudit.Operation.UPDATE, "update",
                    o.getStatus().name(), null, summary(o, p.lines().size()));
            return o.getId();
        });
    }

    // ------------------------------------------------------------------ place

    /**
     * Place a DRAFT: the customer account must be able to order (a credit problem only = placed on a CREDIT hold), the
     * order becomes revision 1, and every line gets a reservation (ALLOCATE command) at its group's ship-from facility.
     */
    public long place(String tenant, String number, String comment) {
        String tenantId = tenants.operate(tenant, Permission.TAKE_ORDER).tenantId();
        OrderHeader peek = orders.findByTenantIdAndOrderNumber(tenantId, number).orElseThrow(() -> new ApiException.NotFound("Order", number));
        RemoteServices.Readiness ready = remote.readiness(tenantId, peek.getCustomerRef(), "customerAccountNumber");
        List<String> blockers = new ArrayList<>();
        List<String> credit = new ArrayList<>();
        for (int i = 0; i < ready.blockerCodes().size(); i++) {
            String code = ready.blockerCodes().get(i);
            String why = ready.blockers().get(i);
            if (code.equals("NO_SHIP_TO")) {
                continue;                       // the account's default address; the order carries its own ship-to
            }
            if (creditOnly(code, why)) {
                credit.add(why);
            } else {
                blockers.add(why);
            }
        }
        if (!blockers.isEmpty()) {
            throw new ApiException.BusinessRule("CUSTOMER_NOT_READY", "Account " + peek.getCustomerRef() + " cannot order now: " + String.join("; ", blockers));
        }
        boolean creditHold = !credit.isEmpty();
        long id = runner.decide(tenant, Permission.TAKE_ORDER, number, comment, ctx -> {
            OrderHeader o = lock(ctx.tenantId(), number);
            requireStatus(o, OrderHeader.Status.DRAFT, "placed again");
            List<OrderLine> ls = lines.findByTenantIdAndOrderIdOrderByLineNumber(ctx.tenantId(), o.getId());
            if (ls.isEmpty()) {
                throw new ApiException.BusinessRule("NO_LINES", "Order " + number + " has no lines");
            }
            o.setStatus(OrderHeader.Status.PLACED);
            o.setPlacedAt(ctx.now());
            o.setRevision(1);
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            journal.orderStatus(ctx, o, OrderHeader.Status.DRAFT.name(), "PLACED", comment);
            snapshot(ctx, o, ls);
            Map<Long, OrderDeliveryGroup> gs = groupsById(o);
            for (OrderLineDelivery d : deliveries.findByTenantIdAndOrderIdOrderById(ctx.tenantId(), o.getId())) {
                OrderLine l = ls.stream().filter(x -> x.getId().equals(d.getLineId())).findFirst().orElseThrow();
                log.allocate(ctx, o, l, gs.get(d.getGroupId()), d.getQuantity());
                l.setStatus(OrderLine.Status.ALLOCATING);
                l.touch(ctx.who(), ctx.now());
            }
            lines.flush();
            Map<String, Object> data = summary(o, ls.size());
            data.put("creditHold", creditHold);
            data.put("warnings", ready.warnings());
            journal.event(ctx.tenantId(), "Order", o.getId(), o.version(), number, "OrderPlaced", BusinessAudit.Operation.UPDATE, "place",
                    o.getStatus().name(), comment, data);
            if (creditHold) {
                addHold(ctx, o, "CREDIT", "CREDIT_NOT_APPROVED", "Placed on hold: " + String.join("; ", credit));
            }
            return o.getId();
        });
        dispatcher.sendOrder(id);
        return id;
    }

    /**
     * A credit matter for finance, not a reason to refuse the order: the account's credit is not approved, or
     * customer-master holds the account on a CREDIT hold ("CREDIT hold #12 (...)"). The order is placed on a CREDIT hold.
     */
    static boolean creditOnly(String code, String why) {
        return code.equals("CREDIT_NOT_APPROVED") || code.equals("ON_HOLD") && why != null && why.startsWith("CREDIT ");
    }

    // ------------------------------------------------------------------ cancel

    /**
     * Cancel a whole order: a DRAFT (TAKE_ORDER) simply becomes CANCELLED; a placed order (MANAGE) cancels every line's
     * open quantity, which must not be with the warehouse yet, and gives its stock back.
     */
    public long cancel(String tenant, String number, String reason, String comment) {
        String tenantId = tenants.read(tenant).tenantId();
        OrderHeader peek = orders.findByTenantIdAndOrderNumber(tenantId, number).orElseThrow(() -> new ApiException.NotFound("Order", number));
        Permission perm = peek.getStatus() == OrderHeader.Status.DRAFT ? Permission.TAKE_ORDER : Permission.MANAGE;
        if (comment == null || comment.isBlank()) {
            throw new ApiException.BusinessRule("COMMENT_REQUIRED", "comment: say why the order is cancelled");
        }
        long id = runner.decide(tenant, perm, number, comment, ctx -> {
            OrderHeader o = lock(ctx.tenantId(), number);
            if (o.getStatus() == OrderHeader.Status.DRAFT) {
                o.setStatus(OrderHeader.Status.CANCELLED);
                o.touch(ctx.who(), ctx.now());
                orders.saveAndFlush(o);
                journal.orderStatus(ctx, o, OrderHeader.Status.DRAFT.name(), "CANCELLED", comment);
                journal.event(ctx.tenantId(), "Order", o.getId(), o.version(), number, "OrderCancelled", BusinessAudit.Operation.UPDATE,
                        "cancel", o.getStatus().name(), comment, summary(o, 0));
                return o.getId();
            }
            requireLive(o);
            List<OrderLine> ls = lines.findByTenantIdAndOrderIdOrderByLineNumber(ctx.tenantId(), o.getId());
            Map<Long, OrderState.LineFigures> fig = state.figures(o, ls);
            for (OrderLine l : ls) {
                if (fig.get(l.getId()).releasedOpen().signum() > 0) {
                    throw new ApiException.BusinessRule("RELEASED_TO_WAREHOUSE", "Line " + l.getLineNumber() + " has "
                            + OrderJournal.plain(fig.get(l.getId()).releasedOpen()) + " " + l.getUomCode()
                            + " with the warehouse; ship it or wait for warehouse-outbound to cancel it");
                }
            }
            int n = 0;
            for (OrderLine l : ls) {
                BigDecimal open = OrderState.open(l);
                if (open.signum() > 0) {
                    cancelQty(ctx, o, l, open, reason == null ? "CUSTOMER_REQUEST" : reason, comment, "cancel:" + o.getOrderNumber() + ":" + l.getLineNumber());
                    n++;
                }
            }
            if (n == 0) {
                throw new ApiException.BusinessRule("NOTHING_TO_CANCEL", "Order " + number + " has nothing open");
            }
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            journal.event(ctx.tenantId(), "Order", o.getId(), o.version(), number, "OrderCancellationRequested", BusinessAudit.Operation.UPDATE,
                    "cancel", o.getStatus().name(), comment, Map.of("lines", n));
            state.refresh(ctx, o, "CANCELLED", comment);
            return o.getId();
        });
        dispatcher.sendOrder(id);
        return id;
    }

    /** Cancel (part of) one placed line. Idempotency-Key = the cancellation's request key. */
    public CommandRunner.Result cancelLine(String tenant, String number, CancelLineBody b, String key, String source) {
        check.valid(b);
        CommandRunner.Result r = runner.run(tenant, Permission.MANAGE, "order.cancel-line:" + number, key, source, number, b, ctx -> {
            OrderHeader o = lock(ctx.tenantId(), number);
            requireLive(o);
            OrderLine l = lines.findByTenantIdAndOrderIdAndLineNumber(ctx.tenantId(), o.getId(), b.lineNumber())
                    .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_LINE", "lineNumber: order " + number + " has no line " + b.lineNumber()));
            OrderState.LineFigures f = state.figures(o, List.of(l)).get(l.getId());
            BigDecimal cancellable = f.open().subtract(f.releasedOpen());
            BigDecimal qty = b.quantity() == null ? cancellable : b.quantity();
            if (cancellable.signum() <= 0) {
                throw new ApiException.BusinessRule("NOTHING_TO_CANCEL", "Line " + l.getLineNumber() + " has nothing open that is not with the warehouse");
            }
            if (qty.compareTo(cancellable) > 0) {
                throw new ApiException.BusinessRule("CANCEL_MORE_THAN_OPEN", "quantity: only " + OrderJournal.plain(cancellable) + " " + l.getUomCode()
                        + " of line " + l.getLineNumber() + " can be cancelled (open and not with the warehouse)");
            }
            cancelQty(ctx, o, l, qty, b.reasonCode(), b.comment(), key);
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            journal.event(ctx.tenantId(), "Order", o.getId(), o.version(), number, "OrderLineCancelled", BusinessAudit.Operation.UPDATE,
                    "cancel-line", o.getStatus().name(), b.comment(), Map.of("lineNumber", l.getLineNumber(), "quantity", OrderJournal.plain(qty),
                            "reasonCode", b.reasonCode()));
            state.refresh(ctx, o, "LINE_CANCELLED", b.comment());
            return o.getId();
        });
        if (!r.replayed()) {
            dispatcher.sendOrder(r.id());
        }
        return r;
    }

    /**
     * Cancels {@code qty} of a line: open backorders first (nothing to give back), then what inventory holds for it
     * (RELEASE commands, latest reservation first).
     */
    private void cancelQty(CommandRunner.Ctx ctx, OrderHeader o, OrderLine l, BigDecimal qty, String reason, String comment, String key) {
        String requestKey = key.length() > 64 ? key.substring(0, 64) : key;
        if (cancellations.findByTenantIdAndRequestKey(ctx.tenantId(), requestKey).isPresent()) {
            throw new ApiException.Conflict("CANCELLATION_EXISTS", "Cancellation " + requestKey + " was already recorded");
        }
        BigDecimal rest = qty;
        List<Backorder> open = backorders.findByTenantIdAndOrderLineIdInOrderById(ctx.tenantId(), List.of(l.getId())).stream()
                .filter(x -> x.getStatus() == Backorder.Status.OPEN).toList().reversed();
        for (Backorder bo : open) {
            if (rest.signum() == 0) {
                break;
            }
            BigDecimal take = bo.getQuantity().min(rest);
            if (take.compareTo(bo.getQuantity()) == 0) {
                bo.setStatus(Backorder.Status.CANCELLED);
            } else {
                bo.setQuantity(bo.getQuantity().subtract(take));
            }
            bo.touch(ctx.who(), ctx.now());
            rest = rest.subtract(take);
        }
        backorders.flush();
        if (rest.signum() > 0) {
            Map<Long, BigDecimal> passed = state.onFulfillmentLines(ctx.tenantId(), o.getId());
            for (NetworkReservation r : reservations.findByTenantIdAndOrderLineIdOrderById(ctx.tenantId(), l.getId()).reversed()) {
                if (rest.signum() == 0) {
                    break;
                }
                if (r.getStatus() == NetworkReservation.Status.PENDING) {
                    throw new ApiException.Conflict("ALLOCATION_IN_PROGRESS", "Line " + l.getLineNumber()
                            + " is still waiting for inventory to answer; cancel it once the reservation is settled");
                }
                if (r.getStatus() == NetworkReservation.Status.FAILED) {
                    rest = rest.subtract(dropFailed(ctx, o, l, r, rest));
                    continue;
                }
                BigDecimal free = OrderState.free(l, r, passed.getOrDefault(r.getId(), BigDecimal.ZERO));
                if (free.signum() <= 0) {
                    continue;
                }
                BigDecimal take = free.min(rest);
                // always an explicit quantity: part of the reservation may be with the warehouse or shipped, not issued yet
                log.release(ctx, o, r, OrderState.toBase(l, take));
                rest = rest.subtract(take);
            }
        }
        if (rest.signum() > 0) {
            throw new ApiException.BusinessRule("CANCEL_MORE_THAN_OPEN", "Line " + l.getLineNumber() + ": " + OrderJournal.plain(rest) + " " + l.getUomCode()
                    + " is neither backordered nor held in inventory");
        }
        l.setCancelledQty(l.getCancelledQty().add(qty));
        l.touch(ctx.who(), ctx.now());
        lines.flush();
        OrderCancellation c = new OrderCancellation(ctx.tenantId(), l.getId(), requestKey, qty, reason, comment, ctx.now());
        c.setStatus("APPLIED");
        c.setResolvedAt(ctx.now());
        c.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        cancellations.save(c);
    }

    /**
     * A reservation whose ALLOCATE failed holds nothing in inventory: cancelling takes from it directly. The failed
     * command is settled (CONFIRMED, result 0) so a resend cannot reserve cancelled stock; what is not cancelled is
     * asked of inventory again as a new reservation. Returns the line-unit quantity taken.
     */
    private BigDecimal dropFailed(CommandRunner.Ctx ctx, OrderHeader o, OrderLine l, NetworkReservation r, BigDecimal rest) {
        BigDecimal asked = OrderState.toLineUnits(l, r.getRequestedQty());
        BigDecimal take = asked.min(rest);
        for (InventoryCommand c : commands.findByTenantIdAndOrderIdAndStatus(ctx.tenantId(), o.getId(), InventoryCommand.Status.FAILED)) {
            if (c.getReservationId().equals(r.getId()) && c.getCommandType() == InventoryCommand.Type.ALLOCATE) {
                c.setStatus(InventoryCommand.Status.CONFIRMED);
                c.setResultQty(BigDecimal.ZERO);
                c.setConfirmedAt(ctx.now());
                c.setNextAttemptAt(null);
                String note = "Not sent again: line " + l.getLineNumber() + " was cancelled. Last error: " + c.getLastError();
                c.setLastError(note.length() > 1000 ? note.substring(0, 1000) : note);
                c.touch(ctx.who(), ctx.now());
            }
        }
        commands.flush();
        r.setStatus(NetworkReservation.Status.RELEASED);
        r.touch(ctx.who(), ctx.now());
        reservations.saveAndFlush(r);
        BigDecimal remainder = asked.subtract(take);
        if (remainder.signum() > 0) {
            OrderDeliveryGroup g = groups.findByTenantIdAndId(ctx.tenantId(), r.getGroupId()).orElseThrow();
            log.allocate(ctx, o, l, g, remainder);
        }
        return take;
    }

    // ------------------------------------------------------------------ holds

    /** Put a placed order on hold (one active hold per type). Nothing is released to the warehouse while one is active. */
    public long hold(String tenant, String number, HoldBody b) {
        check.valid(b);
        String type = OrderBuilder.up(b.holdType());
        if (!OrderRequests.HOLD_TYPES.contains(type)) {
            throw new ApiException.BusinessRule("UNKNOWN_HOLD_TYPE", "holdType must be one of " + OrderRequests.HOLD_TYPES);
        }
        return runner.decide(tenant, Permission.HOLD, number, b, ctx -> {
            OrderHeader o = lock(ctx.tenantId(), number);
            requireLive(o);
            addHold(ctx, o, type, b.reasonCode(), b.comment());
            return o.getId();
        });
    }

    private void addHold(CommandRunner.Ctx ctx, OrderHeader o, String type, String reason, String comment) {
        boolean active = holds.findByTenantIdAndOrderIdOrderById(ctx.tenantId(), o.getId()).stream()
                .anyMatch(h -> h.getHoldType().equals(type) && h.getStatus() == OrderHold.Status.ACTIVE);
        if (active) {
            throw new ApiException.Conflict("HOLD_ALREADY_ACTIVE", "Order " + o.getOrderNumber() + " already has an active " + type + " hold");
        }
        OrderHold h = new OrderHold(ctx.tenantId(), o.getId(), type);
        h.setStatus(OrderHold.Status.ACTIVE);
        h.setReasonCode(reason);
        h.setComment(comment == null ? null : comment.length() > 1000 ? comment.substring(0, 1000) : comment);
        h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        holds.saveAndFlush(h);
        journal.event(ctx.tenantId(), "OrderHold", h.getId(), h.version(), o.getOrderNumber(), "OrderHoldPlaced", BusinessAudit.Operation.CREATE,
                "hold", "ACTIVE", comment, Map.of("holdType", type, "reasonCode", reason));
    }

    /** Release the active hold of a type; release to the warehouse is possible again once no hold is active. */
    public long releaseHold(String tenant, String number, String holdType, String comment) {
        String type = OrderBuilder.up(holdType);
        return runner.decide(tenant, Permission.HOLD, number, comment, ctx -> {
            OrderHeader o = lock(ctx.tenantId(), number);
            OrderHold h = holds.findByTenantIdAndOrderIdOrderById(ctx.tenantId(), o.getId()).stream()
                    .filter(x -> x.getHoldType().equals(type) && x.getStatus() == OrderHold.Status.ACTIVE).findFirst()
                    .orElseThrow(() -> new ApiException.BusinessRule("NO_ACTIVE_HOLD", "Order " + number + " has no active " + type + " hold"));
            h.setStatus(OrderHold.Status.RELEASED);
            h.setReleasedAt(ctx.now());
            h.touch(ctx.who(), ctx.now());
            holds.saveAndFlush(h);
            journal.event(ctx.tenantId(), "OrderHold", h.getId(), h.version(), number, "OrderHoldReleased", BusinessAudit.Operation.UPDATE,
                    "release-hold", "RELEASED", comment, Map.of("holdType", type));
            return o.getId();
        });
    }

    // ------------------------------------------------------------------ close

    /** Close a SHIPPED order (nothing open any more). */
    public long close(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.MANAGE, number, comment, ctx -> {
            OrderHeader o = lock(ctx.tenantId(), number);
            requireStatus(o, OrderHeader.Status.SHIPPED, "closed (only a SHIPPED order closes; cancel what is still open first)");
            o.setStatus(OrderHeader.Status.CLOSED);
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            journal.orderStatus(ctx, o, OrderHeader.Status.SHIPPED.name(), "CLOSED", comment);
            journal.event(ctx.tenantId(), "Order", o.getId(), o.version(), number, "OrderClosed", BusinessAudit.Operation.UPDATE, "close",
                    o.getStatus().name(), comment, summary(o, 0));
            return o.getId();
        });
    }

    // ------------------------------------------------------------------ helpers

    OrderHeader lock(String tenantId, String number) {
        OrderHeader o = orders.findByTenantIdAndOrderNumber(tenantId, number).orElseThrow(() -> new ApiException.NotFound("Order", number));
        return orders.lockById(o.getId());
    }

    static void requireStatus(OrderHeader o, OrderHeader.Status s, String what) {
        if (o.getStatus() != s) {
            throw new ApiException.Conflict("INVALID_TRANSITION", "Order " + o.getOrderNumber() + " is " + o.getStatus() + " and cannot be " + what);
        }
    }

    /** Placed and not finished. */
    static void requireLive(OrderHeader o) {
        switch (o.getStatus()) {
            case DRAFT -> throw new ApiException.Conflict("INVALID_TRANSITION", "Order " + o.getOrderNumber() + " is a DRAFT: place it first");
            case SHIPPED, CLOSED, CANCELLED -> throw new ApiException.Conflict("INVALID_TRANSITION",
                    "Order " + o.getOrderNumber() + " is " + o.getStatus() + ": nothing is open");
            default -> { }
        }
    }

    Map<Long, OrderDeliveryGroup> groupsById(OrderHeader o) {
        Map<Long, OrderDeliveryGroup> m = new LinkedHashMap<>();
        groups.findByTenantIdAndOrderIdOrderByGroupNumber(o.getTenantId(), o.getId()).forEach(g -> m.put(g.getId(), g));
        return m;
    }

    /** Revision 1: the order as placed, canonical JSON. */
    private void snapshot(CommandRunner.Ctx ctx, OrderHeader o, List<OrderLine> ls) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("orderNumber", o.getOrderNumber());
        s.put("customerAccountNumber", o.getCustomerRef());
        s.put("legalEntityCode", o.getOrganizationRef());
        s.put("currencyCode", o.getCurrencyCode());
        s.put("grandTotal", o.getGrandTotal().toPlainString());
        List<Map<String, Object>> lv = new ArrayList<>();
        for (OrderLine l : ls) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("lineNumber", l.getLineNumber());
            x.put("itemCode", l.getItemRef());
            x.put("quantity", OrderJournal.plain(l.getOrderedQty()));
            x.put("uomCode", l.getUomCode());
            x.put("unitPrice", OrderJournal.plain(l.getUnitPrice()));
            lv.add(x);
        }
        s.put("lines", lv);
        OrderRevision r = new OrderRevision(ctx.tenantId(), o.getId(), o.getRevision(), json.write(s), ctx.now());
        r.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        revisions.save(r);
    }

    static Map<String, Object> summary(OrderHeader o, int lineCount) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("orderNumber", o.getOrderNumber());
        m.put("customerAccountNumber", o.getCustomerRef());
        m.put("legalEntityCode", o.getOrganizationRef());
        m.put("orderType", o.getOrderType());
        m.put("currencyCode", o.getCurrencyCode());
        m.put("grandTotal", o.getGrandTotal().toPlainString());
        if (lineCount > 0) {
            m.put("lines", lineCount);
        }
        return m;
    }
}
