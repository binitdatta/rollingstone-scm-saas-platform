package com.rollingstone.scm.warehouseoutbound.engine;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundAddress;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundOrder;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices;
import com.rollingstone.scm.warehouseoutbound.tenant.InboxEvent;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantRegistry;

/**
 * Turns the fulfillment orders order-management-service releases into outbound orders. It reads
 * {@code FulfillmentReleased} from scm.order.events.v1 (payload.data: order and fulfillment numbers, facility, owner =
 * legal entity, customer, ship-to address, the hand-off command id, and per line the order line number, item, quantity
 * in the order's unit and in the base unit, and the inventory allocation key that holds its stock) and answers with
 * {@code OutboundAccepted} on scm.warehouse-outbound.events.v1.
 *
 * <p>Exactly-once effect: inbox_event holds the ids of applied events (same transaction), and outbound_order is unique
 * per hand-off command id, so a fulfillment order that order management hands off again (its resend) is accepted once
 * and answered again. An event without what the warehouse needs (an older order-management that sent no owner) is
 * logged and skipped: nothing can be picked for it.</p>
 */
@Component
@ConditionalOnProperty(name = "scm.order-events.enabled", havingValue = "true", matchIfMissing = true)
public class OutboundIntake {

    static final String CONSUMER = "warehouse-outbound-order-events";
    static final String SOURCE = "ORDER_MANAGEMENT";
    private static final Logger log = LoggerFactory.getLogger(OutboundIntake.class);
    private static final Set<String> URGENT = Set.of("EXPRESS", "NEXT_DAY", "OVERNIGHT", "SAME_DAY", "PRIORITY");

    /** What the event says about one line. */
    record LineIn(int lineNumber, String itemCode, BigDecimal baseQuantity, String baseUom, String uomCode, BigDecimal baseUnitsPerUom,
                  String allocationKey) {
    }

    /** What the event says about the fulfillment order (null when something the warehouse needs is missing). */
    record Released(String orderNumber, String fulfillmentNumber, String facilityCode, String ownerCode, String customerCode, String channelCode,
                    String fulfillmentMethod, String serviceLevel, UUID commandId, Instant promiseAt, Map<String, String> shipTo,
                    List<LineIn> lines) {
    }

    private final CommandRunner runner;
    private final OutboundOrder.Repository orders;
    private final OutboundLine.Repository lines;
    private final OutboundAddress.Repository addresses;
    private final InboxEvent.Repository inbox;
    private final TenantRegistry.Repository registry;
    private final OutboundJournal journal;
    private final Numbers numbers;
    private final JsonSupport json;

    public OutboundIntake(CommandRunner runner, OutboundOrder.Repository orders, OutboundLine.Repository lines, OutboundAddress.Repository addresses,
                          InboxEvent.Repository inbox, TenantRegistry.Repository registry, OutboundJournal journal, Numbers numbers, JsonSupport json) {
        this.runner = runner;
        this.orders = orders;
        this.lines = lines;
        this.addresses = addresses;
        this.inbox = inbox;
        this.registry = registry;
        this.journal = journal;
        this.numbers = numbers;
        this.json = json;
    }

    @KafkaListener(id = "warehouse-outbound-order-events", topics = "${scm.order-events.topic:scm.order.events.v1}")
    public void onOrderEvent(String value) {
        JsonNode e;
        try {
            e = json.read(value);
        } catch (RuntimeException bad) {
            log.warn("Ignoring an order event that is not JSON");
            return;
        }
        if (!"FulfillmentReleased".equals(text(e, "eventType"))) {
            return;
        }
        UUID eventId = uuid(text(e, "eventId"));
        String tenantId = text(e, "tenantId");
        if (eventId == null || tenantId == null || TenantRegistry.PLATFORM.equals(tenantId)) {
            return;
        }
        if (registry.findById(tenantId).filter(t -> t.getStatus() == TenantRegistry.Status.ACTIVE).isEmpty()) {
            log.warn("FulfillmentReleased {} for tenant {} skipped: the tenant is not active here", eventId, tenantId);
            return;
        }
        Released r = parse(e.path("payload").path("data"));
        if (r == null) {
            log.warn("FulfillmentReleased {} (tenant {}) skipped: it lacks what the warehouse needs (owner, facility, lines with allocation keys)."
                    + " Hand the fulfillment order off again from order management once it sends them.", eventId, tenantId);
            return;
        }
        runner.system(tenantId, "intake:" + r.fulfillmentNumber(), ctx -> {
            if (inbox.existsById(new InboxEvent.Key(tenantId, CONSUMER, eventId))) {
                return null;
            }
            inbox.save(new InboxEvent(tenantId, CONSUMER, eventId, ctx.now()));
            accept(ctx, r);
            return null;
        });
    }

    /** The outbound order for a released fulfillment order: created once, OutboundAccepted on every hand-off. */
    OutboundOrder accept(CommandRunner.Ctx ctx, Released r) {
        byte[] command = OutboundJournal.bytes(r.commandId());
        OutboundOrder existing = orders.findByTenantIdAndSourceCommandId(ctx.tenantId(), command)
                .or(() -> orders.findByTenantIdAndSourceSystemAndFulfillmentRef(ctx.tenantId(), SOURCE, r.fulfillmentNumber())).orElse(null);
        OutboundOrder o;
        boolean created = existing == null;
        if (created) {
            o = new OutboundOrder(ctx.tenantId(), r.facilityCode(), r.ownerCode(), numbers.next("OB"), r.orderNumber(), command, SOURCE,
                    r.fulfillmentNumber(), r.fulfillmentMethod() == null ? "SHIP" : r.fulfillmentMethod());
            o.setServiceLevel(r.serviceLevel());
            o.setChannelCode(r.channelCode() == null ? "UNKNOWN" : r.channelCode());
            o.setDestinationType("CUSTOMER");
            o.setDestinationRef(r.customerCode());
            o.setPriority(r.serviceLevel() != null && URGENT.contains(r.serviceLevel()) ? 10 : 50);
            o.setStatus(OutboundOrder.Status.RECEIVED);
            o.setShipBy(r.promiseAt());
            o.setPartialAllowed(true);
            o.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            int n = 0;
            for (LineIn in : r.lines()) {
                OutboundLine l = new OutboundLine(ctx.tenantId(), o.getId(), ++n, in.lineNumber(), in.allocationKey(), in.uomCode(),
                        in.baseUnitsPerUom(), null, in.itemCode(), in.baseQuantity(), in.baseUom());
                l.setCancelledQty(BigDecimal.ZERO);
                l.setShippedQty(BigDecimal.ZERO);
                l.setPickedQty(BigDecimal.ZERO);
                l.setShortQty(BigDecimal.ZERO);
                l.setStatus(OutboundLine.Status.OPEN);
                l.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                lines.saveAndFlush(l);
                journal.lineStatus(ctx, l, null);
            }
            Map<String, String> a = r.shipTo();
            if (a != null && a.get("line1") != null && a.get("city") != null && a.get("countryCode") != null) {
                OutboundAddress addr = new OutboundAddress(ctx.tenantId(), o.getId(), "SHIP_TO", a.getOrDefault("name", r.customerCode() == null ? "-" : r.customerCode()),
                        a.get("line1"), a.get("line2"), a.get("city"), a.get("subdivision"), a.get("postalCode"), a.get("countryCode"));
                addr.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                addresses.save(addr);
            }
            journal.orderStatus(ctx, o, null, "FULFILLMENT_RELEASED", null);
        } else {
            o = orders.lockById(existing.getId());
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
        }
        Map<String, Object> data = InventoryDispatcher.header(o);
        data.put("commandId", r.commandId().toString());
        data.put("outboundId", o.getId());
        data.put("status", o.getStatus().name());
        data.put("firstAcceptance", created);
        journal.event(ctx.tenantId(), "OutboundOrder", o.getId(), o.version(), o.getOutboundNumber(), "OutboundAccepted",
                created ? BusinessAudit.Operation.CREATE : BusinessAudit.Operation.UPDATE, "accepted", o.getStatus().name(), null, data);
        log.info("Outbound order {} {} for fulfillment order {} (order {})", o.getOutboundNumber(), created ? "created" : "accepted again",
                r.fulfillmentNumber(), r.orderNumber());
        return o;
    }

    // ------------------------------------------------------------------ parsing

    static Released parse(JsonNode d) {
        String order = text(d, "orderNumber");
        String fulfillment = text(d, "fulfillmentNumber");
        String facility = text(d, "facilityCode");
        String owner = text(d, "ownerCode");
        UUID command = uuid(text(d, "commandId"));
        if (order == null || fulfillment == null || facility == null || owner == null || command == null || !d.path("lines").isArray()
                || d.path("lines").isEmpty()) {
            return null;
        }
        List<LineIn> ls = new ArrayList<>();
        for (JsonNode l : d.path("lines")) {
            BigDecimal base = RemoteServices.dec(l.path("baseQuantity"));
            String key = text(l, "allocationKey");
            String item = text(l, "itemCode");
            if (base == null || base.signum() <= 0 || key == null || item == null || !l.path("lineNumber").canConvertToInt()) {
                return null;
            }
            BigDecimal factor = RemoteServices.dec(l.path("baseUnitsPerUom"));
            BigDecimal qty = RemoteServices.dec(l.path("quantity"));
            if (factor == null || factor.signum() <= 0) {
                factor = qty != null && qty.signum() > 0 ? OutboundState.norm(base.divide(qty, OutboundState.SCALE, java.math.RoundingMode.HALF_UP)) : BigDecimal.ONE;
            }
            String uom = text(l, "uomCode");
            String baseUom = text(l, "baseUomCode");
            ls.add(new LineIn(l.path("lineNumber").asInt(), item.toUpperCase(Locale.ROOT), base, baseUom == null ? (uom == null ? "EA" : uom) : baseUom,
                    uom == null ? (baseUom == null ? "EA" : baseUom) : uom, factor, key));
        }
        Map<String, String> shipTo = null;
        JsonNode a = d.path("shipTo");
        if (a.isObject()) {
            shipTo = new LinkedHashMap<>();
            for (String f : List.of("name", "line1", "line2", "city", "subdivision", "postalCode", "countryCode")) {
                String v = text(a, f);
                if (v != null) {
                    shipTo.put(f, v);
                }
            }
        }
        Instant promise = null;
        String p = text(d, "promiseAt");
        if (p != null) {
            try {
                promise = Instant.parse(p);
            } catch (RuntimeException ignored) {
                // not a timestamp: no ship-by date
            }
        }
        return new Released(order, fulfillment, facility, owner, text(d, "customerCode"), text(d, "channelCode"), text(d, "fulfillmentMethod"),
                text(d, "serviceLevel"), command, promise, shipTo, ls);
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
