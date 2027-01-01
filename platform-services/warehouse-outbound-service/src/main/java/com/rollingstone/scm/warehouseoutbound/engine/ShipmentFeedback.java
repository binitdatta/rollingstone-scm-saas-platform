package com.rollingstone.scm.warehouseoutbound.engine;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.warehouseoutbound.change.BusinessAudit;
import com.rollingstone.scm.warehouseoutbound.common.json.JsonSupport;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundOrder;
import com.rollingstone.scm.warehouseoutbound.outbound.ShipmentLineProjection;
import com.rollingstone.scm.warehouseoutbound.outbound.ShipmentProjection;
import com.rollingstone.scm.warehouseoutbound.tenant.InboxEvent;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantRegistry;

/**
 * Follows the shipment shipping-service makes of a staged outbound order ({@code scm.shipping.events.v1}).
 * ShipmentCreated, ShipmentBooked, ShipmentBookingVoided and ShipmentManifested move the shipment shown on the order
 * (shipment_projection: status, carrier, tracking number). {@code ShipmentShipped} (its manifest was closed, or its truck left) ships
 * the order: the shipped quantity of every line, a shipment line per line, {@code OutboundShipped} for order
 * management (the same payload as before shipping-service existed, so order management is unchanged) and the order SHIPPED.
 *
 * <p>Exactly-once effect: inbox_event holds the ids of applied events (same transaction); shipment lines are unique per
 * source event id, derived from shipping's ship-confirmation id and the line; a shipment already SHIPPED here is not
 * shipped again.</p>
 */
@Component
@ConditionalOnProperty(name = "scm.shipping-events.enabled", havingValue = "true", matchIfMissing = true)
public class ShipmentFeedback {

    static final String CONSUMER = "warehouse-outbound-shipping-events";
    private static final Logger log = LoggerFactory.getLogger(ShipmentFeedback.class);
    private static final Set<String> FOLLOWED = Set.of("ShipmentCreated", "ShipmentBooked", "ShipmentBookingVoided", "ShipmentManifested",
            "ShipmentShipped");

    private final CommandRunner runner;
    private final OutboundOrder.Repository orders;
    private final OutboundLine.Repository lines;
    private final ShipmentProjection.Repository shipments;
    private final ShipmentLineProjection.Repository shipmentLines;
    private final InboxEvent.Repository inbox;
    private final TenantRegistry.Repository registry;
    private final OutboundState state;
    private final OutboundJournal journal;
    private final JsonSupport json;

    public ShipmentFeedback(CommandRunner runner, OutboundOrder.Repository orders, OutboundLine.Repository lines,
                            ShipmentProjection.Repository shipments, ShipmentLineProjection.Repository shipmentLines, InboxEvent.Repository inbox,
                            TenantRegistry.Repository registry, OutboundState state, OutboundJournal journal, JsonSupport json) {
        this.runner = runner;
        this.orders = orders;
        this.lines = lines;
        this.shipments = shipments;
        this.shipmentLines = shipmentLines;
        this.inbox = inbox;
        this.registry = registry;
        this.state = state;
        this.journal = journal;
        this.json = json;
    }

    @KafkaListener(id = "warehouse-outbound-shipping-events", topics = "${scm.shipping-events.topic:scm.shipping.events.v1}")
    public void onShippingEvent(String value) {
        JsonNode e;
        try {
            e = json.read(value);
        } catch (RuntimeException bad) {
            log.warn("Ignoring a shipping event that is not JSON");
            return;
        }
        String type = text(e, "eventType");
        if (type == null || !FOLLOWED.contains(type)) {
            return;
        }
        UUID eventId = uuid(text(e, "eventId"));
        String tenantId = text(e, "tenantId");
        JsonNode d = e.path("payload").path("data");
        String outbound = text(d, "outboundNumber");
        String shipment = text(d, "shipmentNumber");
        if (eventId == null || tenantId == null || outbound == null || shipment == null || TenantRegistry.PLATFORM.equals(tenantId)) {
            return;
        }
        if (registry.findById(tenantId).filter(t -> t.getStatus() == TenantRegistry.Status.ACTIVE).isEmpty()) {
            log.warn("{} {} for tenant {} skipped: the tenant is not active here", type, eventId, tenantId);
            return;
        }
        runner.system(tenantId, "shipping:" + shipment, ctx -> {
            if (inbox.existsById(new InboxEvent.Key(tenantId, CONSUMER, eventId))) {
                return null;
            }
            inbox.save(new InboxEvent(tenantId, CONSUMER, eventId, ctx.now()));
            OutboundOrder o0 = orders.findByTenantIdAndOutboundNumber(tenantId, outbound).orElse(null);
            if (o0 == null) {
                log.warn("{} {} names outbound order {} that tenant {} does not have: skipped", type, eventId, outbound, tenantId);
                return null;
            }
            OutboundOrder o = orders.lockById(o0.getId());
            if ("ShipmentShipped".equals(type)) {
                shipped(ctx, o, shipment, d);
            } else {
                follow(ctx, o, shipment, type, d);
            }
            return null;
        });
    }

    private ShipmentProjection projection(CommandRunner.Ctx ctx, OutboundOrder o, String shipment) {
        return shipments.findByTenantIdAndOrderIdOrderById(ctx.tenantId(), o.getId()).stream()
                .filter(s -> s.getShipmentRef().equals(shipment)).findFirst()
                .orElseGet(() -> {
                    ShipmentProjection s = new ShipmentProjection(ctx.tenantId(), o.getId(), shipment);
                    s.setStatus("OPEN");
                    s.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                    return s;
                });
    }

    /** Created, booked, voided, manifested: only the shipment shown on the order moves. */
    void follow(CommandRunner.Ctx ctx, OutboundOrder o, String shipment, String type, JsonNode d) {
        ShipmentProjection s = projection(ctx, o, shipment);
        if ("SHIPPED".equals(s.getStatus())) {
            return; // a late event of a shipment already shipped here
        }
        switch (type) {
            case "ShipmentCreated" -> s.setStatus("OPEN");
            case "ShipmentBooked" -> {
                s.setStatus("BOOKED");
                s.setCarrierRef(text(d, "carrierCode"));
                s.setTrackingNumber(firstTracking(d));
            }
            case "ShipmentBookingVoided" -> {
                s.setStatus("OPEN");
                s.setTrackingNumber(null);
            }
            case "ShipmentManifested" -> s.setStatus("MANIFESTED");
            default -> {
                return;
            }
        }
        if (s.getId() != null) {
            s.touch(ctx.who(), ctx.now());
        }
        shipments.saveAndFlush(s);
    }

    /** The manifest was closed: what shipping confirmed leaves, order management hears OutboundShipped, the order is SHIPPED. */
    void shipped(CommandRunner.Ctx ctx, OutboundOrder o, String shipment, JsonNode d) {
        ShipmentProjection s = projection(ctx, o, shipment);
        if ("SHIPPED".equals(s.getStatus()) || o.getStatus() == OutboundOrder.Status.SHIPPED || o.getStatus() == OutboundOrder.Status.CANCELLED) {
            log.info("ShipmentShipped {} for outbound order {} ({}) already applied", shipment, o.getOutboundNumber(), o.getStatus());
            return;
        }
        String confirmation = text(d, "confirmationId") == null ? shipment : text(d, "confirmationId");
        Instant at = ctx.now();
        try {
            if (text(d, "shippedAt") != null) {
                at = Instant.parse(text(d, "shippedAt"));
            }
        } catch (RuntimeException ignored) {
            // keep now
        }
        s.setStatus("SHIPPED");
        s.setCarrierRef(text(d, "carrierCode"));
        s.setTrackingNumber(text(d, "trackingNumber") != null ? text(d, "trackingNumber") : firstTracking(d));
        s.setShippedAt(at);
        if (s.getId() != null) {
            s.touch(ctx.who(), ctx.now());
        }
        shipments.saveAndFlush(s);

        Map<Long, OutboundLine> mine = state.linesById(o);
        List<Map<String, Object>> lv = new ArrayList<>();
        for (JsonNode x : d.path("lines")) {
            if (!x.path("outboundLineId").canConvertToLong() || !mine.containsKey(x.path("outboundLineId").asLong())) {
                continue;
            }
            BigDecimal q = decimal(x.path("quantity"));
            OutboundLine l = lines.lockById(x.path("outboundLineId").asLong());
            BigDecimal open = l.getPickedQty().subtract(l.getShippedQty());
            if (q == null || q.signum() <= 0 || open.signum() <= 0) {
                continue;
            }
            if (q.compareTo(open) > 0) {
                log.warn("Shipment {} ships {} of line {} of {}, only {} was picked and not shipped: {} counted", shipment, q,
                        l.getOrderLineNumber(), o.getOutboundNumber(), open, open);
                q = open;
            }
            UUID source = UUID.nameUUIDFromBytes((confirmation + ":" + l.getId()).getBytes(StandardCharsets.UTF_8));
            ShipmentLineProjection sl = new ShipmentLineProjection(ctx.tenantId(), o.getId(), s.getId(), l.getId(), OutboundJournal.bytes(source), q, at);
            sl.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            shipmentLines.save(sl);
            l.setShippedQty(l.getShippedQty().add(q));
            l.touch(ctx.who(), ctx.now());
            lines.saveAndFlush(l);
            lv.add(InventoryDispatcher.lineEntry(l, q, null));
        }
        o.touch(ctx.who(), ctx.now());
        orders.saveAndFlush(o);
        Map<String, Object> data = InventoryDispatcher.header(o);
        data.put("shipmentNumber", shipment);
        data.put("carrierCode", s.getCarrierRef());
        data.put("serviceCode", text(d, "serviceCode"));
        data.put("trackingNumber", s.getTrackingNumber());
        data.put("bookingReference", text(d, "bookingReference"));
        data.put("manifestNumber", text(d, "manifestNumber"));
        data.put("loadNumber", text(d, "loadNumber"));
        data.put("shippedAt", at.toString());
        data.put("lines", lv);
        journal.event(ctx.tenantId(), "OutboundOrder", o.getId(), o.version(), o.getOutboundNumber(), "OutboundShipped", BusinessAudit.Operation.UPDATE,
                "ship", "SHIPPED", (text(d, "loadNumber") == null ? "manifest " + text(d, "manifestNumber") + " closed" : "load " + text(d, "loadNumber") + " left") + " in shipping-service", data);
        state.refresh(ctx, o, "SHIPPED", "shipment " + shipment);
    }

    private static String firstTracking(JsonNode d) {
        for (JsonNode p : d.path("packages")) {
            String t = text(p, "trackingNumber");
            if (t != null) {
                return t;
            }
        }
        return null;
    }

    private static BigDecimal decimal(JsonNode n) {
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
        JsonNode v = node.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        String s = v.asString();
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static UUID uuid(String s) {
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
