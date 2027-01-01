package com.rollingstone.scm.ordermanagement.engine;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import com.rollingstone.scm.ordermanagement.change.BusinessAudit;
import com.rollingstone.scm.ordermanagement.common.json.JsonSupport;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.order.Backorder;
import com.rollingstone.scm.ordermanagement.order.FulfillmentDispatch;
import com.rollingstone.scm.ordermanagement.order.FulfillmentEvent;
import com.rollingstone.scm.ordermanagement.order.FulfillmentLine;
import com.rollingstone.scm.ordermanagement.order.FulfillmentOrder;
import com.rollingstone.scm.ordermanagement.order.NetworkReservation;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderLine;
import com.rollingstone.scm.ordermanagement.order.OrderLineSerial;
import com.rollingstone.scm.ordermanagement.order.ReservationEvent;
import com.rollingstone.scm.ordermanagement.tenant.InboxEvent;

/**
 * Follows warehouse-outbound-service ({@code scm.warehouse-outbound.events.v1}) for the fulfillment orders this service
 * released. Events of one outbound order come on one partition, in the order they happened.
 *
 * <ul>
 *   <li>OutboundAccepted: the hand-off is ACCEPTED (with the outbound order's id).</li>
 *   <li>OutboundPicked: inventory issued a pick; the reservation takes inventory's totals (issued) and the fulfillment
 *       order records a PICKED event.</li>
 *   <li>OutboundShorted (a short pick, a cancelled line, or stock inventory no longer held at release): the fulfillment
 *       line shrinks by that quantity (CANCELLED when nothing is left), the reservation takes inventory's totals
 *       (released) and a backorder opens for the order line - an order manager reallocates it.</li>
 *   <li>OutboundShipped: the fulfillment lines and the order lines count what left the building.</li>
 * </ul>
 * Exactly-once effect: inbox_event holds the ids of applied events (same transaction). Reservation totals only ever go
 * up (inventory's own figures), so a late or repeated report cannot count twice. Other event types are ignored.
 */
@Component
@ConditionalOnProperty(name = "scm.outbound-events.enabled", havingValue = "true", matchIfMissing = true)
public class OutboundEvents {

    static final String CONSUMER = "order-management-outbound-events";
    private static final Logger log = LoggerFactory.getLogger(OutboundEvents.class);
    private static final List<String> HANDLED = List.of("OutboundAccepted", "OutboundPicked", "OutboundShorted", "OutboundShipped");

    private final CommandRunner runner;
    private final InboxEvent.Repository inbox;
    private final OrderHeader.Repository orders;
    private final OrderLine.Repository lines;
    private final FulfillmentOrder.Repository fulfillments;
    private final FulfillmentLine.Repository fulfillmentLines;
    private final FulfillmentDispatch.Repository dispatches;
    private final FulfillmentEvent.Repository events;
    private final NetworkReservation.Repository reservations;
    private final ReservationEvent.Repository reservationEvents;
    private final Backorder.Repository backorders;
    private final OrderLineSerial.Repository serials;
    private final OrderState state;
    private final OrderJournal journal;
    private final JsonSupport json;

    public OutboundEvents(CommandRunner runner, InboxEvent.Repository inbox, OrderHeader.Repository orders, OrderLine.Repository lines,
                          FulfillmentOrder.Repository fulfillments, FulfillmentLine.Repository fulfillmentLines,
                          FulfillmentDispatch.Repository dispatches, FulfillmentEvent.Repository events, NetworkReservation.Repository reservations,
                          ReservationEvent.Repository reservationEvents, Backorder.Repository backorders, OrderLineSerial.Repository serials,
                          OrderState state, OrderJournal journal, JsonSupport json) {
        this.runner = runner;
        this.inbox = inbox;
        this.orders = orders;
        this.lines = lines;
        this.fulfillments = fulfillments;
        this.fulfillmentLines = fulfillmentLines;
        this.dispatches = dispatches;
        this.events = events;
        this.reservations = reservations;
        this.reservationEvents = reservationEvents;
        this.backorders = backorders;
        this.serials = serials;
        this.state = state;
        this.journal = journal;
        this.json = json;
    }

    @KafkaListener(id = "order-management-outbound-events", topics = "${scm.outbound-events.topic:scm.warehouse-outbound.events.v1}")
    public void onOutboundEvent(String value) {
        JsonNode e;
        try {
            e = json.read(value);
        } catch (RuntimeException bad) {
            log.warn("Ignoring a warehouse-outbound event that is not JSON");
            return;
        }
        String type = text(e, "eventType");
        UUID eventId = uuid(text(e, "eventId"));
        String tenantId = text(e, "tenantId");
        if (type == null || !HANDLED.contains(type) || eventId == null || tenantId == null) {
            return;
        }
        JsonNode d = e.path("payload").path("data");
        String fulfillmentNumber = text(d, "fulfillmentNumber");
        if (fulfillmentNumber == null) {
            return;
        }
        runner.system(tenantId, "outbound:" + fulfillmentNumber, ctx -> {
            if (inbox.existsById(new InboxEvent.Key(tenantId, CONSUMER, eventId))) {
                return null;
            }
            inbox.save(new InboxEvent(tenantId, CONSUMER, eventId, ctx.now()));
            FulfillmentOrder f0 = fulfillments.findByTenantIdAndFulfillmentNumber(tenantId, fulfillmentNumber).orElse(null);
            if (f0 == null) {
                log.warn("{} {} names fulfillment order {}, which tenant {} does not have here: skipped", type, eventId, fulfillmentNumber, tenantId);
                return null;
            }
            OrderHeader o = orders.lockById(f0.getOrderId());
            FulfillmentOrder f = fulfillments.lockById(f0.getId());
            switch (type) {
                case "OutboundAccepted" -> accepted(ctx, f, d);
                case "OutboundPicked" -> picked(ctx, o, f, d, eventId);
                case "OutboundShorted" -> shorted(ctx, o, f, d, eventId);
                case "OutboundShipped" -> shipped(ctx, o, f, d, eventId);
                default -> { }
            }
            return null;
        });
    }

    // ------------------------------------------------------------------ accepted

    private void accepted(CommandRunner.Ctx ctx, FulfillmentOrder f, JsonNode d) {
        UUID command = uuid(text(d, "commandId"));
        for (FulfillmentDispatch x : dispatches.findByTenantIdAndFulfillmentIdOrderById(ctx.tenantId(), f.getId())) {
            if (command != null && !command.equals(OrderJournal.uuid(x.getCommandId()))) {
                continue;
            }
            if ("ACCEPTED".equals(x.getStatus())) {
                return; // the warehouse answered a resent hand-off again
            }
            x.setStatus("ACCEPTED");
            x.setAcceptedAt(ctx.now());
            if (x.getSentAt() == null) {
                x.setSentAt(ctx.now());
            }
            if (d.path("outboundId").isNumber()) {
                x.setExternalFulfillmentRef(d.path("outboundId").asLong());
            }
            x.touch(ctx.who(), ctx.now());
            dispatches.saveAndFlush(x);
            f.touch(ctx.who(), ctx.now());
            fulfillments.saveAndFlush(f);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("fulfillmentNumber", f.getFulfillmentNumber());
            data.put("outboundNumber", text(d, "outboundNumber"));
            data.put("commandId", command == null ? null : command.toString());
            journal.event(ctx.tenantId(), "FulfillmentOrder", f.getId(), f.version(), f.getFulfillmentNumber(), "FulfillmentAccepted",
                    BusinessAudit.Operation.UPDATE, "handoff.accepted", f.getStatus().name(), null, data);
            return;
        }
        log.warn("OutboundAccepted for {} names a hand-off command this service does not know: skipped", f.getFulfillmentNumber());
    }

    // ------------------------------------------------------------------ picked

    private void picked(CommandRunner.Ctx ctx, OrderHeader o, FulfillmentOrder f, JsonNode d, UUID eventId) {
        List<Map<String, Object>> lv = new ArrayList<>();
        int i = 0;
        for (JsonNode x : d.path("lines")) {
            Target t = target(ctx, f, x);
            if (t == null) {
                continue;
            }
            BigDecimal base = dec(x.path("baseQuantity"));
            mirror(ctx, t.reservation(), x.path("allocation"), sourceId(d, eventId, i), "ISSUED");
            BigDecimal q = OrderState.toLineUnits(t.line(), base);
            fulfillmentEvent(ctx, f, t.fulfillmentLine(), sourceId(d, eventId, i++), "PICKED", q);
            units(ctx, t, x.path("serialNumbers"));
            lv.add(Map.of("lineNumber", t.line().getLineNumber(), "quantity", OrderJournal.plain(q), "uomCode", t.line().getUomCode()));
        }
        if (lv.isEmpty()) {
            return;
        }
        f.touch(ctx.who(), ctx.now());
        fulfillments.saveAndFlush(f);
        journal.event(ctx.tenantId(), "FulfillmentOrder", f.getId(), f.version(), f.getFulfillmentNumber(), "FulfillmentPicked",
                BusinessAudit.Operation.UPDATE, "picked", f.getStatus().name(), null,
                Map.of("fulfillmentNumber", f.getFulfillmentNumber(), "orderNumber", o.getOrderNumber(), "lines", lv));
    }

    /** Which serial-numbered units leave for the order line: a return is compared with them later. */
    private void units(CommandRunner.Ctx ctx, Target t, JsonNode list) {
        for (JsonNode n : list) {
            String s = n.asString("").trim();
            Long fl = t.fulfillmentLine().getId();
            if (s.isEmpty() || serials.existsByTenantIdAndFulfillmentLineIdAndSerialNumber(ctx.tenantId(), fl, s)) {
                continue;
            }
            OrderLineSerial u = new OrderLineSerial(ctx.tenantId(), t.line().getId(), fl, t.line().getItemRef(), s, ctx.now());
            u.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            serials.save(u);
        }
    }

    // ------------------------------------------------------------------ shorted

    private void shorted(CommandRunner.Ctx ctx, OrderHeader o, FulfillmentOrder f, JsonNode d, UUID eventId) {
        String kind = text(d, "kind");
        List<Map<String, Object>> lv = new ArrayList<>();
        int i = 0;
        for (JsonNode x : d.path("lines")) {
            Target t = target(ctx, f, x);
            if (t == null) {
                continue;
            }
            BigDecimal base = dec(x.path("baseQuantity"));
            if (base == null || base.signum() <= 0) {
                continue;
            }
            mirror(ctx, t.reservation(), x.path("allocation"), sourceId(d, eventId, i), "RELEASED");
            OrderLine l = lines.lockById(t.line().getId());
            FulfillmentLine fl = fulfillmentLines.lockById(t.fulfillmentLine().getId());
            BigDecimal q = OrderState.toLineUnits(l, base).min(fl.getQuantity().subtract(fl.getShippedQty()));
            if (q.signum() <= 0) {
                continue;
            }
            BigDecimal left = fl.getQuantity().subtract(q);
            if (left.signum() <= 0) {
                fl.setStatus(FulfillmentLine.Status.CANCELLED); // quantity stays (CHECK quantity > 0): the line is simply off
            } else {
                fl.setQuantity(left);
                if (fl.getShippedQty().compareTo(left) >= 0) {
                    fl.setStatus(FulfillmentLine.Status.SHIPPED);
                }
            }
            fl.touch(ctx.who(), ctx.now());
            fulfillmentLines.saveAndFlush(fl);
            Backorder b = new Backorder(ctx.tenantId(), l.getId(), t.reservation().getGroupId(), q);
            b.setStatus(Backorder.Status.OPEN);
            b.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            backorders.save(b);
            fulfillmentEvent(ctx, f, fl, sourceId(d, eventId, i++), "SHORTED", q);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", l.getLineNumber());
            m.put("quantity", OrderJournal.plain(q));
            m.put("uomCode", l.getUomCode());
            m.put("backordered", OrderJournal.plain(q));
            lv.add(m);
        }
        if (lv.isEmpty()) {
            return;
        }
        rollUp(f);
        f.touch(ctx.who(), ctx.now());
        fulfillments.saveAndFlush(f);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("fulfillmentNumber", f.getFulfillmentNumber());
        data.put("orderNumber", o.getOrderNumber());
        data.put("kind", kind);
        data.put("reasonCode", text(d, "reasonCode"));
        data.put("lines", lv);
        journal.event(ctx.tenantId(), "FulfillmentOrder", f.getId(), f.version(), f.getFulfillmentNumber(), "FulfillmentShorted",
                BusinessAudit.Operation.UPDATE, "shorted", f.getStatus().name(), null, data);
        state.refresh(ctx, o, "WAREHOUSE_SHORT", null);
    }

    // ------------------------------------------------------------------ shipped

    private void shipped(CommandRunner.Ctx ctx, OrderHeader o, FulfillmentOrder f, JsonNode d, UUID eventId) {
        List<Map<String, Object>> lv = new ArrayList<>();
        int i = 0;
        for (JsonNode x : d.path("lines")) {
            Target t = target(ctx, f, x);
            if (t == null) {
                continue;
            }
            BigDecimal base = dec(x.path("baseQuantity"));
            if (base == null || base.signum() <= 0) {
                continue;
            }
            OrderLine l = lines.lockById(t.line().getId());
            FulfillmentLine fl = fulfillmentLines.lockById(t.fulfillmentLine().getId());
            BigDecimal q = OrderState.toLineUnits(l, base).min(fl.getQuantity().subtract(fl.getShippedQty()));
            if (q.signum() <= 0) {
                continue;
            }
            fl.setShippedQty(fl.getShippedQty().add(q));
            fl.setStatus(fl.getShippedQty().compareTo(fl.getQuantity()) >= 0 ? FulfillmentLine.Status.SHIPPED : FulfillmentLine.Status.PARTIALLY_SHIPPED);
            fl.touch(ctx.who(), ctx.now());
            fulfillmentLines.saveAndFlush(fl);
            l.setFulfilledQty(l.getFulfilledQty().add(q));
            l.touch(ctx.who(), ctx.now());
            lines.saveAndFlush(l);
            fulfillmentEvent(ctx, f, fl, sourceId(d, eventId, i++), "SHIPPED", q);
            lv.add(Map.of("lineNumber", l.getLineNumber(), "itemCode", l.getItemRef(), "quantity", OrderJournal.plain(q), "uomCode", l.getUomCode()));
        }
        if (lv.isEmpty()) {
            return;
        }
        rollUp(f);
        f.touch(ctx.who(), ctx.now());
        fulfillments.saveAndFlush(f);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderNumber", o.getOrderNumber());
        data.put("fulfillmentNumber", f.getFulfillmentNumber());
        data.put("facilityCode", f.getFacilityRef());
        data.put("shipmentNumber", text(d, "shipmentNumber"));
        data.put("carrierCode", text(d, "carrierCode"));
        data.put("trackingNumber", text(d, "trackingNumber"));
        data.put("lines", lv);
        journal.event(ctx.tenantId(), "FulfillmentOrder", f.getId(), f.version(), f.getFulfillmentNumber(), "FulfillmentShipped",
                BusinessAudit.Operation.UPDATE, "ship", f.getStatus().name(), null, data);
        state.refresh(ctx, o, "SHIPPED", null);
    }

    // ------------------------------------------------------------------ helpers

    /** A fulfillment line of this fulfillment order, found by the allocation key (= reservation key) and order line number. */
    record Target(FulfillmentLine fulfillmentLine, OrderLine line, NetworkReservation reservation) {
    }

    private Target target(CommandRunner.Ctx ctx, FulfillmentOrder f, JsonNode x) {
        String key = text(x, "allocationKey");
        NetworkReservation r = key == null ? null : reservations.findByTenantIdAndReservationKey(ctx.tenantId(), key).orElse(null);
        if (r == null) {
            log.warn("Warehouse line of {} names allocation {} this service does not know: skipped", f.getFulfillmentNumber(), key);
            return null;
        }
        for (FulfillmentLine fl : fulfillmentLines.findByTenantIdAndFulfillmentIdOrderById(ctx.tenantId(), f.getId())) {
            if (r.getId().equals(fl.getReservationId())) {
                OrderLine l = lines.findByTenantIdAndId(ctx.tenantId(), fl.getOrderLineId()).orElseThrow();
                return new Target(fl, l, reservations.lockById(r.getId()));
            }
        }
        log.warn("Allocation {} is on no line of fulfillment order {}: skipped", key, f.getFulfillmentNumber());
        return null;
    }

    /**
     * Inventory's totals for the allocation key as warehouse-outbound reported them: reserved as is (inventory's figure),
     * issued and released never lower than already recorded. A reservation event records the change.
     */
    private void mirror(CommandRunner.Ctx ctx, NetworkReservation r, JsonNode a, UUID eventId, String eventType) {
        if (!a.isObject()) {
            return;
        }
        BigDecimal before = "ISSUED".equals(eventType) ? r.getIssuedQty() : r.getReleasedQty();
        ObjectNode merged = json.mapper().createObjectNode();
        BigDecimal reserved = dec(a.path("reserved"));
        if (reserved != null) {
            merged.put("reserved", reserved); // what inventory really holds for the key (less, when it was NOT_RESERVED at release)
        }
        BigDecimal issued = dec(a.path("issued"));
        BigDecimal released = dec(a.path("released"));
        merged.put("issued", issued == null ? r.getIssuedQty() : issued.max(r.getIssuedQty()));
        merged.put("released", released == null ? r.getReleasedQty() : released.max(r.getReleasedQty()));
        InventoryDispatcher.mirror(r, merged);
        InventoryDispatcher.settle(r);
        r.touch(ctx.who(), ctx.now());
        reservations.saveAndFlush(r);
        BigDecimal after = "ISSUED".equals(eventType) ? r.getIssuedQty() : r.getReleasedQty();
        BigDecimal delta = after.subtract(before);
        if (delta.signum() > 0) {
            ReservationEvent e = new ReservationEvent(ctx.tenantId(), r.getId(), OrderJournal.bytes(eventId), eventType, delta, ctx.now());
            e.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            reservationEvents.save(e);
        }
    }

    /** CANCELLED when every line is off, SHIPPED when every line that is not is shipped, PARTIALLY_SHIPPED when some is. */
    private void rollUp(FulfillmentOrder f) {
        List<FulfillmentLine> ls = fulfillmentLines.findByTenantIdAndFulfillmentIdOrderById(f.getTenantId(), f.getId());
        List<FulfillmentLine> live = ls.stream().filter(x -> x.getStatus() != FulfillmentLine.Status.CANCELLED).toList();
        if (live.isEmpty()) {
            f.setStatus(FulfillmentOrder.Status.CANCELLED);
        } else if (live.stream().allMatch(x -> x.getShippedQty().compareTo(x.getQuantity()) >= 0)) {
            f.setStatus(FulfillmentOrder.Status.SHIPPED);
        } else if (live.stream().anyMatch(x -> x.getShippedQty().signum() > 0)) {
            f.setStatus(FulfillmentOrder.Status.PARTIALLY_SHIPPED);
        }
    }

    private void fulfillmentEvent(CommandRunner.Ctx ctx, FulfillmentOrder f, FulfillmentLine fl, UUID id, String type, BigDecimal q) {
        byte[] key = OrderJournal.bytes(id);
        if (events.existsByTenantIdAndSourceEventId(ctx.tenantId(), key)) {
            return;
        }
        FulfillmentEvent e = new FulfillmentEvent(ctx.tenantId(), f.getId(), fl.getId(), key, type, q, ctx.now());
        e.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        events.save(e);
    }

    /** One id per line of one warehouse event (its inventory command id when it has one). */
    private static UUID sourceId(JsonNode d, UUID eventId, int line) {
        UUID command = uuid(text(d, "commandId"));
        UUID base = command != null ? command : eventId;
        return line == 0 ? base : UUID.nameUUIDFromBytes((base + ":" + line).getBytes(StandardCharsets.UTF_8));
    }

    private static BigDecimal dec(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) {
            return null;
        }
        try {
            return n.isNumber() ? n.decimalValue() : new BigDecimal(n.asString().trim());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() || v.asString("").isBlank() ? null : v.asString();
    }

    private static UUID uuid(String s) {
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
