package com.rollingstone.scm.ordermanagement.engine;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.ordermanagement.change.BusinessAudit;
import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.common.security.Permission;
import com.rollingstone.scm.ordermanagement.config.ScmOrderProperties;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.order.Backorder;
import com.rollingstone.scm.ordermanagement.order.InventoryCommand;
import com.rollingstone.scm.ordermanagement.order.NetworkReservation;
import com.rollingstone.scm.ordermanagement.order.OrderDeliveryGroup;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderLine;
import com.rollingstone.scm.ordermanagement.order.ReservationEvent;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices.Delivery;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices.Owner;

/**
 * Sends the command log to inventory-service. Each command is read in a short transaction, sent over HTTP with NO
 * transaction open, and its outcome applied in another short transaction (order row locked first, then the command:
 * the same order as every order command, so they cannot deadlock). The command id is inventory's Idempotency-Key,
 * so a resend after a lost answer is counted once.
 *
 * <ul>
 *   <li>ALLOCATE -> POST /api/v1/allocations (allowPartial): the reservation takes inventory's reserved quantity;
 *       the short part becomes a backorder. "Nothing available" (422 INSUFFICIENT_AVAILABLE) is an answer, not a
 *       failure: the whole quantity is backordered.</li>
 *   <li>RELEASE -> POST /api/v1/allocations/{key}/release (an order line was cancelled).</li>
 *   <li>ISSUE -> POST /api/v1/allocations/{key}/issue (shipped).</li>
 * </ul>
 * After each answer the reservation mirrors inventory's totals (reserved, issued, released) and the order's statuses
 * are worked out again. Calls go as scm-order-management-service with {@code X-On-Behalf-Of} = the person who made the
 * change. A 5xx / timeout is retried with doubling back-off; a refusal (4xx) or too many attempts makes the command
 * FAILED until an order manager resends it.
 */
@Component
public class InventoryDispatcher {

    private static final Logger log = LoggerFactory.getLogger(InventoryDispatcher.class);

    /** A command ready to send. */
    record Outgoing(String tenantId, String path, Map<String, Object> body, String key, String onBehalfOf) {
    }

    private final ScmOrderProperties.Dispatch config;
    private final RemoteServices remote;
    private final CommandRunner runner;
    private final OrderJournal journal;
    private final OrderState state;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final InventoryCommand.Repository commands;
    private final NetworkReservation.Repository reservations;
    private final ReservationEvent.Repository reservationEvents;
    private final Backorder.Repository backorders;
    private final OrderHeader.Repository orders;
    private final OrderLine.Repository lines;
    private final OrderDeliveryGroup.Repository groups;

    public InventoryDispatcher(ScmOrderProperties properties, RemoteServices remote, CommandRunner runner, OrderJournal journal,
                               @Lazy OrderState state, PlatformTransactionManager txm, Clock clock, InventoryCommand.Repository commands,
                               NetworkReservation.Repository reservations, ReservationEvent.Repository reservationEvents,
                               Backorder.Repository backorders, OrderHeader.Repository orders, OrderLine.Repository lines,
                               OrderDeliveryGroup.Repository groups) {
        this.config = properties.dispatch();
        this.remote = remote;
        this.runner = runner;
        this.journal = journal;
        this.state = state;
        this.tx = new TransactionTemplate(txm);
        this.clock = clock;
        this.commands = commands;
        this.reservations = reservations;
        this.reservationEvents = reservationEvents;
        this.backorders = backorders;
        this.orders = orders;
        this.lines = lines;
        this.groups = groups;
    }

    // ------------------------------------------------------------------ scheduling

    @Scheduled(fixedDelayString = "${scm.dispatch.interval:5s}", initialDelayString = "${scm.dispatch.interval:5s}")
    public void sendDue() {
        if (!config.enabled()) {
            return;
        }
        try {
            List<Long> due = tx.execute(s -> commands.due(InventoryCommand.Status.PENDING, clock.instant(), PageRequest.of(0, config.batchSize()))
                    .stream().map(InventoryCommand::getId).toList());
            due.forEach(this::send);
        } catch (RuntimeException e) {
            log.warn("Dispatch round failed: {}", e.toString());
        }
    }

    /** Send every PENDING command of an order now (right after the change that wrote them, or a resend). */
    public void sendOrder(long orderId) {
        List<Long> ids = tx.execute(s -> orders.findById(orderId).map(o ->
                commands.findByTenantIdAndOrderIdAndStatus(o.getTenantId(), orderId, InventoryCommand.Status.PENDING).stream()
                        .map(InventoryCommand::getId).toList()).orElse(List.of()));
        ids.forEach(this::send);
    }

    // ------------------------------------------------------------------ one command

    public void send(long commandId) {
        Outgoing out;
        try {
            out = tx.execute(s -> prepare(commandId));
        } catch (RuntimeException e) {
            log.warn("Inventory command {} cannot be prepared: {}", commandId, e.toString());
            return;
        }
        if (out == null) {
            return;
        }
        Delivery d = remote.deliver(Owner.INVENTORY, out.tenantId(), out.path(), out.body(), out.key(), out.onBehalfOf());
        try {
            runner.system(out.tenantId(), "inventory-command:" + commandId, ctx -> {
                apply(ctx, commandId, d);
                return null;
            });
        } catch (RuntimeException e) {
            // the answer is lost for now; the command stays PENDING and is sent again (same key: counted once)
            log.warn("Answer to inventory command {} could not be stored: {}", commandId, e.toString());
        }
    }

    private Outgoing prepare(long commandId) {
        InventoryCommand c = commands.findById(commandId).orElse(null);
        if (c == null || c.getStatus() != InventoryCommand.Status.PENDING) {
            return null;
        }
        String t = c.getTenantId();
        NetworkReservation r = reservations.findByTenantIdAndId(t, c.getReservationId()).orElseThrow();
        String key = OrderJournal.uuid(c.getCommandId()).toString();
        Map<String, Object> b = new LinkedHashMap<>();
        String path;
        switch (c.getCommandType()) {
            case ALLOCATE -> {
                OrderHeader o = orders.findByTenantIdAndId(t, c.getOrderId()).orElseThrow();
                OrderLine l = lines.findByTenantIdAndId(t, r.getOrderLineId()).orElseThrow();
                OrderDeliveryGroup g = groups.findByTenantIdAndId(t, r.getGroupId()).orElseThrow();
                b.put("facilityCode", r.getFacilityRef());
                b.put("ownerCode", r.getOwnerRef());
                b.put("itemCode", r.getItemRef());
                b.put("quantity", c.getQuantity());
                b.put("demandType", "SALES_ORDER");
                b.put("demandRef", o.getOrderNumber());
                b.put("demandLineRef", "L" + l.getLineNumber() + "-G" + g.getGroupNumber());
                b.put("allocationKey", r.getReservationKey());
                b.put("allowPartial", true);
                path = "/api/v1/allocations";
            }
            case RELEASE -> {
                if (c.getQuantity() != null) {
                    b.put("quantity", c.getQuantity());
                }
                b.put("reasonCode", "ORDER_CANCELLED");
                path = "/api/v1/allocations/" + r.getReservationKey() + "/release";
            }
            case ISSUE -> {
                b.put("quantity", c.getQuantity());
                path = "/api/v1/allocations/" + r.getReservationKey() + "/issue";
            }
            default -> throw new IllegalStateException(c.getCommandType().name());
        }
        return new Outgoing(t, path, b, key, c.getOnBehalfOf());
    }

    private void apply(CommandRunner.Ctx ctx, long commandId, Delivery d) {
        InventoryCommand peek = commands.findById(commandId).orElseThrow();
        OrderHeader o = orders.lockById(peek.getOrderId());
        InventoryCommand c = commands.lockById(commandId);
        // a late success still counts: inventory did it (e.g. after an order manager resent a FAILED command)
        if (c.getStatus() != InventoryCommand.Status.PENDING && !(c.getStatus() == InventoryCommand.Status.FAILED && d.confirmed())) {
            return;
        }
        NetworkReservation r = reservations.lockById(c.getReservationId());
        c.setAttempts(c.getAttempts() + 1);
        boolean nothingAvailable = c.getCommandType() == InventoryCommand.Type.ALLOCATE && "INSUFFICIENT_AVAILABLE".equals(d.errorCode());
        boolean nothingReserved = c.getCommandType() == InventoryCommand.Type.RELEASE && "NOTHING_RESERVED".equals(d.errorCode());
        String event;
        if (d.confirmed() || nothingAvailable || nothingReserved) {
            c.setStatus(InventoryCommand.Status.CONFIRMED);
            c.setConfirmedAt(ctx.now());
            c.setNextAttemptAt(null);
            c.setLastError(nothingAvailable || nothingReserved ? truncate(d.error()) : null);
            BigDecimal before = switch (c.getCommandType()) {
                case ALLOCATE -> r.getReservedQty();
                case RELEASE -> r.getReleasedQty();
                case ISSUE -> r.getIssuedQty();
            };
            if (d.confirmed()) {
                mirror(r, d.body());
                c.setTargetReference(d.body().path("allocationKey").asString(null));
            }
            if (c.getCommandType() == InventoryCommand.Type.ALLOCATE) {
                allocated(ctx, o, r, nothingAvailable);
            }
            BigDecimal after = switch (c.getCommandType()) {
                case ALLOCATE -> r.getReservedQty();
                case RELEASE -> r.getReleasedQty();
                case ISSUE -> r.getIssuedQty();
            };
            BigDecimal delta = after.subtract(before);
            c.setResultQty(delta.max(BigDecimal.ZERO));
            if (delta.signum() > 0) {
                ReservationEvent e = new ReservationEvent(ctx.tenantId(), r.getId(), c.getCommandId(),
                        c.getCommandType() == InventoryCommand.Type.ALLOCATE ? "ALLOCATED" : c.getCommandType() == InventoryCommand.Type.RELEASE ? "RELEASED" : "ISSUED",
                        delta, ctx.now());
                e.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                reservationEvents.save(e);
            }
            settle(r);
            event = "InventoryCommandConfirmed";
        } else if (d.outcome() == Delivery.Outcome.RETRY && c.getAttempts() < config.maxAttempts()) {
            c.setLastError(truncate(d.error()));
            c.setNextAttemptAt(ctx.now().plus(backoff(c.getAttempts())));
            c.touch(ctx.who(), ctx.now());
            commands.save(c);
            return; // still PENDING: no event for every retry
        } else {
            c.setStatus(InventoryCommand.Status.FAILED);
            c.setLastError(truncate(d.error()));
            c.setNextAttemptAt(null);
            if (c.getCommandType() == InventoryCommand.Type.ALLOCATE) {
                r.setStatus(NetworkReservation.Status.FAILED);
            }
            event = "InventoryCommandFailed";
        }
        r.touch(ctx.who(), ctx.now());
        reservations.saveAndFlush(r);
        c.touch(ctx.who(), ctx.now());
        commands.saveAndFlush(c);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNumber", o.getOrderNumber());
        data.put("commandId", OrderJournal.uuid(c.getCommandId()).toString());
        data.put("commandType", c.getCommandType().name());
        data.put("allocationKey", r.getReservationKey());
        data.put("itemCode", r.getItemRef());
        data.put("facilityCode", r.getFacilityRef());
        data.put("quantity", OrderJournal.plain(c.getQuantity()));
        data.put("result", OrderJournal.plain(c.getResultQty()));
        data.put("reservationStatus", r.getStatus().name());
        data.put("attempts", c.getAttempts());
        data.put("error", c.getLastError());
        journal.event(ctx.tenantId(), "InventoryCommand", c.getId(), c.version(), data.get("commandId").toString(), event,
                BusinessAudit.Operation.UPDATE, "inventory-command." + c.getStatus().name().toLowerCase(), c.getStatus().name(), null, data);
        state.refresh(ctx, o, "INVENTORY_" + c.getCommandType().name(), null);
    }

    /** The reservation takes inventory's own totals: a resend or a late answer cannot count twice. */
    private static void mirror(NetworkReservation r, JsonNode a) {
        BigDecimal reserved = dec(a.path("reserved"));
        if (reserved != null) {
            r.setReservedQty(reserved.min(r.getRequestedQty()));
        }
        BigDecimal issued = dec(a.path("issued"));
        if (issued != null) {
            r.setIssuedQty(issued);
        }
        BigDecimal released = dec(a.path("released"));
        if (released != null) {
            r.setReleasedQty(released);
        }
        if (a.path("id").isNumber()) {
            r.setInventoryAllocationRef(a.path("id").asLong());
        }
    }

    /** Inventory answered an ALLOCATE: the short part (all of it when nothing was available) is backordered. */
    private void allocated(CommandRunner.Ctx ctx, OrderHeader o, NetworkReservation r, boolean nothingAvailable) {
        if (nothingAvailable) {
            r.setReservedQty(BigDecimal.ZERO);
        }
        BigDecimal shortBase = r.getRequestedQty().subtract(r.getReservedQty());
        r.setStatus(r.getReservedQty().signum() == 0 ? NetworkReservation.Status.NOT_AVAILABLE
                : shortBase.signum() > 0 ? NetworkReservation.Status.PARTIALLY_ALLOCATED : NetworkReservation.Status.ALLOCATED);
        if (shortBase.signum() > 0) {
            OrderLine l = lines.findByTenantIdAndId(ctx.tenantId(), r.getOrderLineId()).orElseThrow();
            Backorder b = new Backorder(ctx.tenantId(), l.getId(), r.getGroupId(), OrderState.toLineUnits(l, shortBase));
            b.setStatus(Backorder.Status.OPEN);
            b.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            backorders.save(b);
        }
    }

    /** A reservation inventory no longer holds anything for is ISSUED (something shipped) or RELEASED. */
    private static void settle(NetworkReservation r) {
        if (r.getStatus() == NetworkReservation.Status.PENDING || r.getStatus() == NetworkReservation.Status.FAILED
                || r.getStatus() == NetworkReservation.Status.NOT_AVAILABLE) {
            return;
        }
        if (r.getReservedQty().signum() > 0 && OrderState.held(r).signum() <= 0) {
            r.setStatus(r.getIssuedQty().signum() > 0 ? NetworkReservation.Status.ISSUED : NetworkReservation.Status.RELEASED);
        }
    }

    // ------------------------------------------------------------------ resend

    /** An order manager sends the FAILED commands of an order again (after fixing the cause). Attempts start from zero. */
    public int resend(String tenant, String orderNumber) {
        long[] orderId = new long[1];
        int n = runner.decide(tenant, Permission.MANAGE, orderNumber, orderNumber, ctx -> {
            OrderHeader o0 = orders.findByTenantIdAndOrderNumber(ctx.tenantId(), orderNumber).orElseThrow(() -> new ApiException.NotFound("Order", orderNumber));
            OrderHeader o = orders.lockById(o0.getId());
            orderId[0] = o.getId();
            List<InventoryCommand> failed = commands.findByTenantIdAndOrderIdAndStatus(ctx.tenantId(), o.getId(), InventoryCommand.Status.FAILED);
            if (failed.isEmpty()) {
                throw new ApiException.Conflict("NOTHING_TO_RESEND", "Order " + orderNumber + " has no FAILED inventory commands");
            }
            for (InventoryCommand c : failed) {
                String previous = c.getLastError();
                c.setStatus(InventoryCommand.Status.PENDING);
                c.setAttempts(0);
                c.setNextAttemptAt(ctx.now().plus(config.firstRetry()));
                c.touch(ctx.who(), ctx.now());
                commands.saveAndFlush(c);
                NetworkReservation r = reservations.lockById(c.getReservationId());
                if (r.getStatus() == NetworkReservation.Status.FAILED) {
                    r.setStatus(NetworkReservation.Status.PENDING);
                    r.touch(ctx.who(), ctx.now());
                    reservations.saveAndFlush(r);
                }
                journal.event(ctx.tenantId(), "InventoryCommand", c.getId(), c.version(), OrderJournal.uuid(c.getCommandId()).toString(),
                        "InventoryCommandResent", BusinessAudit.Operation.UPDATE, "inventory-command.resend", "PENDING", null,
                        Map.of("commandType", c.getCommandType().name(), "previousError", previous == null ? "" : previous));
            }
            state.refresh(ctx, o, "RESENT", null);
            return failed.size();
        });
        sendOrder(orderId[0]);
        return n;
    }

    // ------------------------------------------------------------------ helpers

    private Duration backoff(int attempts) {
        Duration d = config.firstRetry().multipliedBy(1L << Math.min(attempts - 1, 20));
        return d.compareTo(config.maxBackoff()) > 0 ? config.maxBackoff() : d;
    }

    private static BigDecimal dec(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) {
            return null;
        }
        if (n.isNumber()) {
            return n.decimalValue();
        }
        try {
            return new BigDecimal(n.asString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String truncate(String s) {
        return s == null ? null : s.length() > 1000 ? s.substring(0, 1000) : s;
    }
}
