package com.rollingstone.scm.ordermanagement.engine;

import java.time.LocalDate;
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

import com.rollingstone.scm.ordermanagement.change.BusinessAudit;
import com.rollingstone.scm.ordermanagement.common.json.JsonSupport;
import com.rollingstone.scm.ordermanagement.order.FulfillmentOrder;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.tenant.InboxEvent;
import com.rollingstone.scm.ordermanagement.tenant.TenantRegistry;

/**
 * Hears from shipping-service ({@code scm.shipping.events.v1}) that the customer has the goods: {@code ShipmentDelivered} puts the
 * day, who signed and what was not in order on the fulfillment order. Delivery is no matter of the warehouse, so it does not
 * come through warehouse-outbound like the shipping. From then on the days to return goods count from the delivery.
 *
 * <p>Exactly-once effect: inbox_event holds the ids of applied events (same transaction).</p>
 */
@Component
@ConditionalOnProperty(name = "scm.shipping-events.enabled", havingValue = "true", matchIfMissing = true)
public class DeliveryEvents {

    static final String CONSUMER = "order-management-shipping-events";
    private static final Logger log = LoggerFactory.getLogger(DeliveryEvents.class);

    private final CommandRunner runner;
    private final InboxEvent.Repository inbox;
    private final TenantRegistry.Repository registry;
    private final OrderHeader.Repository orders;
    private final FulfillmentOrder.Repository fulfillments;
    private final OrderJournal journal;
    private final JsonSupport json;

    public DeliveryEvents(CommandRunner runner, InboxEvent.Repository inbox, TenantRegistry.Repository registry, OrderHeader.Repository orders,
                          FulfillmentOrder.Repository fulfillments, OrderJournal journal, JsonSupport json) {
        this.runner = runner;
        this.inbox = inbox;
        this.registry = registry;
        this.orders = orders;
        this.fulfillments = fulfillments;
        this.journal = journal;
        this.json = json;
    }

    @KafkaListener(id = "order-management-shipping-events", topics = "${scm.shipping-events.topic:scm.shipping.events.v1}")
    public void onShippingEvent(String value) {
        JsonNode e;
        try {
            e = json.read(value);
        } catch (RuntimeException bad) {
            log.warn("Ignoring a shipping event that is not JSON");
            return;
        }
        if (!"ShipmentDelivered".equals(text(e, "eventType"))) {
            return;
        }
        JsonNode d = e.path("payload").path("data");
        String tenantId = text(e, "tenantId");
        String number = text(d, "fulfillmentNumber");
        UUID eventId;
        LocalDate day;
        try {
            eventId = UUID.fromString(String.valueOf(text(e, "eventId")));
            day = LocalDate.parse(String.valueOf(text(d, "deliveredOn")));
        } catch (RuntimeException bad) {
            log.warn("Ignoring a ShipmentDelivered without a valid event id or day");
            return;
        }
        if (tenantId == null || number == null || registry.findById(tenantId).isEmpty()) {
            return;
        }
        runner.system(tenantId, "delivery:" + number, ctx -> {
            if (inbox.existsById(new InboxEvent.Key(tenantId, CONSUMER, eventId))) {
                return null;
            }
            inbox.save(new InboxEvent(tenantId, CONSUMER, eventId, ctx.now()));
            FulfillmentOrder f0 = fulfillments.findByTenantIdAndFulfillmentNumber(tenantId, number).orElse(null);
            if (f0 == null) {
                log.warn("ShipmentDelivered {} names fulfillment order {}, which tenant {} does not have here: skipped", eventId, number, tenantId);
                return null;
            }
            OrderHeader o = orders.lockById(f0.getOrderId());
            FulfillmentOrder f = fulfillments.lockById(f0.getId());
            f.setDeliveredOn(day);
            f.setReceivedBy(text(d, "receivedBy"));
            f.setDeliveryNote(note(d));
            f.touch(ctx.who(), ctx.now());
            fulfillments.saveAndFlush(f);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("orderNumber", o.getOrderNumber());
            data.put("fulfillmentNumber", number);
            data.put("shipmentNumber", text(d, "shipmentNumber"));
            data.put("deliveredOn", day.toString());
            data.put("receivedBy", f.getReceivedBy());
            data.put("note", f.getDeliveryNote());
            journal.event(tenantId, "FulfillmentOrder", f.getId(), f.version(), number, "FulfillmentDelivered", BusinessAudit.Operation.UPDATE, "deliver",
                    f.getStatus().name(), f.getDeliveryNote(), data);
            return null;
        });
    }

    /** "1 damaged, 2 missing", or null when everything arrived in order. */
    static String note(JsonNode d) {
        List<String> parts = new ArrayList<>();
        for (String what : List.of("damaged", "refused", "missing")) {
            int n = d.path(what + "Packages").asInt(0);
            if (n > 0) {
                parts.add(n + " " + what);
            }
        }
        return parts.isEmpty() ? null : "Packages: " + String.join(", ", parts);
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() || v.asString("").isBlank() ? null : v.asString().trim();
    }
}
