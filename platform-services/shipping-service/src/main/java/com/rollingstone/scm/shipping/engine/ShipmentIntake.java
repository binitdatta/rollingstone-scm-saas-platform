package com.rollingstone.scm.shipping.engine;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.shipping.change.BusinessAudit;
import com.rollingstone.scm.shipping.common.json.JsonSupport;
import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.remote.RemoteServices;
import com.rollingstone.scm.shipping.shipment.Shipment;
import com.rollingstone.scm.shipping.shipment.ShipmentAddress;
import com.rollingstone.scm.shipping.shipment.ShipmentLine;
import com.rollingstone.scm.shipping.shipment.ShipmentOrder;
import com.rollingstone.scm.shipping.shipment.ShipmentPackage;
import com.rollingstone.scm.shipping.shipment.ShipmentPackageLine;
import com.rollingstone.scm.shipping.tenant.InboxEvent;
import com.rollingstone.scm.shipping.tenant.TenantRegistry;

/**
 * Turns the outbound orders warehouse-outbound-service stages into shipments. It reads {@code OutboundStaged} from
 * scm.warehouse-outbound.events.v1 (payload.data: the outbound order's id and numbers, facility, owner, customer,
 * service level, ship-by, ship-to address, the picked lines in the base unit, and the handed-off totes with what each
 * holds) and answers with {@code ShipmentCreated} on scm.shipping.events.v1.
 *
 * <p>One shipment per outbound order, one package per tote. Exactly-once effect: inbox_event holds the ids of applied
 * events (same transaction), and shipment_order is unique per outbound order, so a redelivered event makes no second
 * shipment. An event without what shipping needs (no totes, no picked lines) is logged and skipped.</p>
 */
@Component
@ConditionalOnProperty(name = "scm.outbound-events.enabled", havingValue = "true", matchIfMissing = true)
public class ShipmentIntake {

    static final String CONSUMER = "shipping-outbound-events";
    private static final Logger log = LoggerFactory.getLogger(ShipmentIntake.class);

    /** A picked outbound line: its id in warehouse-outbound, the order line number, the item and the picked base quantity. */
    record LineIn(long outboundLineId, int orderLineNumber, String itemCode, BigDecimal quantity, String uom) {
    }

    /** A handed-off tote and what it holds per outbound line (base unit). */
    record ToteIn(long containerId, String barcode, Map<Long, BigDecimal> contents) {
    }

    /** What the event says about the staged outbound order (null when something shipping needs is missing). */
    record Staged(long outboundId, String outboundNumber, String orderNumber, String fulfillmentNumber, String facilityCode, String ownerCode,
                  String customerCode, String serviceLevel, Instant shipBy, Map<String, String> shipTo, List<LineIn> lines, List<ToteIn> totes) {
    }

    private final CommandRunner runner;
    private final Shipment.Repository shipments;
    private final ShipmentOrder.Repository orders;
    private final ShipmentLine.Repository lines;
    private final ShipmentAddress.Repository addresses;
    private final ShipmentPackage.Repository packages;
    private final ShipmentPackageLine.Repository packageLines;
    private final InboxEvent.Repository inbox;
    private final TenantRegistry.Repository registry;
    private final ShippingJournal journal;
    private final Numbers numbers;
    private final JsonSupport json;

    public ShipmentIntake(CommandRunner runner, Shipment.Repository shipments, ShipmentOrder.Repository orders, ShipmentLine.Repository lines,
                          ShipmentAddress.Repository addresses, ShipmentPackage.Repository packages, ShipmentPackageLine.Repository packageLines,
                          InboxEvent.Repository inbox, TenantRegistry.Repository registry, ShippingJournal journal, Numbers numbers, JsonSupport json) {
        this.runner = runner;
        this.shipments = shipments;
        this.orders = orders;
        this.lines = lines;
        this.addresses = addresses;
        this.packages = packages;
        this.packageLines = packageLines;
        this.inbox = inbox;
        this.registry = registry;
        this.journal = journal;
        this.numbers = numbers;
        this.json = json;
    }

    @KafkaListener(id = "shipping-outbound-events", topics = "${scm.outbound-events.topic:scm.warehouse-outbound.events.v1}")
    public void onOutboundEvent(String value) {
        JsonNode e;
        try {
            e = json.read(value);
        } catch (RuntimeException bad) {
            log.warn("Ignoring an outbound event that is not JSON");
            return;
        }
        if (!"OutboundStaged".equals(text(e, "eventType"))) {
            return;
        }
        UUID eventId = uuid(text(e, "eventId"));
        String tenantId = text(e, "tenantId");
        if (eventId == null || tenantId == null || TenantRegistry.PLATFORM.equals(tenantId)) {
            return;
        }
        if (registry.findById(tenantId).filter(t -> t.getStatus() == TenantRegistry.Status.ACTIVE).isEmpty()) {
            log.warn("OutboundStaged {} for tenant {} skipped: the tenant is not active here", eventId, tenantId);
            return;
        }
        Staged s = parse(e.path("payload").path("data"));
        if (s == null) {
            log.warn("OutboundStaged {} (tenant {}) skipped: it lacks what shipping needs (outbound order, facility, owner, picked lines, totes)",
                    eventId, tenantId);
            return;
        }
        runner.system(tenantId, "intake:" + s.outboundNumber(), ctx -> {
            if (inbox.existsById(new InboxEvent.Key(tenantId, CONSUMER, eventId))) {
                return null;
            }
            inbox.save(new InboxEvent(tenantId, CONSUMER, eventId, ctx.now()));
            accept(ctx, s);
            return null;
        });
    }

    /** The shipment of a staged outbound order: created once; a later OutboundStaged for the same order changes nothing. */
    Shipment accept(CommandRunner.Ctx ctx, Staged s) {
        ShipmentOrder known = orders.findByTenantIdAndOutboundOrderRef(ctx.tenantId(), s.outboundId()).orElse(null);
        if (known != null) {
            Shipment existing = shipments.findById(known.getShipmentId()).orElseThrow();
            log.info("Outbound order {} already has shipment {}: nothing to do", s.outboundNumber(), existing.getShipmentNumber());
            return existing;
        }
        Shipment sh = new Shipment(ctx.tenantId(), s.facilityCode(), numbers.next("SH"), s.ownerCode());
        sh.setServiceLevel(s.serviceLevel());
        sh.setMode("PARCEL");
        sh.setDestinationType("CUSTOMER");
        sh.setDestinationRef(s.customerCode());
        sh.setStatus(Shipment.Status.OPEN);
        sh.setShipBy(s.shipBy());
        sh.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        shipments.saveAndFlush(sh);
        ShipmentOrder so = new ShipmentOrder(ctx.tenantId(), sh.getId(), s.outboundId(), s.outboundNumber(), s.orderNumber(), s.fulfillmentNumber());
        so.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        orders.saveAndFlush(so);
        Map<Long, ShipmentLine> byOutboundLine = new HashMap<>();
        for (LineIn in : s.lines()) {
            ShipmentLine l = new ShipmentLine(ctx.tenantId(), so.getId(), in.outboundLineId(), in.orderLineNumber(), in.itemCode(), in.quantity(), in.uom());
            l.setShippedQty(BigDecimal.ZERO);
            l.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            lines.saveAndFlush(l);
            byOutboundLine.put(in.outboundLineId(), l);
        }
        if (s.shipTo() != null) {
            ShipmentAddress a = new ShipmentAddress(ctx.tenantId(), sh.getId(), "SHIP_TO");
            a.setAddressSnapshot(json.write(s.shipTo()));
            a.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            addresses.save(a);
        }
        for (ToteIn t : s.totes()) {
            ShipmentPackage p = new ShipmentPackage(ctx.tenantId(), sh.getId(), t.containerId(), null, t.barcode());
            p.setStatus(ShipmentPackage.Status.OPEN);
            p.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            packages.saveAndFlush(p);
            for (Map.Entry<Long, BigDecimal> c : t.contents().entrySet()) {
                ShipmentLine l = byOutboundLine.get(c.getKey());
                if (l == null || c.getValue().signum() <= 0) {
                    continue;
                }
                ShipmentPackageLine pl = new ShipmentPackageLine(ctx.tenantId(), p.getId(), l.getId(), c.getValue());
                pl.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                packageLines.save(pl);
            }
        }
        journal.shipmentStatus(ctx, sh, null, "OUTBOUND_STAGED", null);
        Map<String, Object> data = ShippingService.header(sh, so);
        data.put("packages", s.totes().stream().map(ToteIn::barcode).toList());
        journal.event(ctx.tenantId(), "Shipment", sh.getId(), sh.version(), sh.getShipmentNumber(), "ShipmentCreated", BusinessAudit.Operation.CREATE,
                "created", sh.getStatus().name(), null, data);
        log.info("Shipment {} created for outbound order {} ({} package(s))", sh.getShipmentNumber(), s.outboundNumber(), s.totes().size());
        return sh;
    }

    // ------------------------------------------------------------------ parsing

    static Staged parse(JsonNode d) {
        String outbound = text(d, "outboundNumber");
        String facility = text(d, "facilityCode");
        String owner = text(d, "ownerCode");
        if (outbound == null || facility == null || owner == null || !d.path("outboundId").canConvertToLong()
                || !d.path("lines").isArray() || !d.path("containers").isArray() || d.path("containers").isEmpty()) {
            return null;
        }
        List<LineIn> ls = new ArrayList<>();
        for (JsonNode l : d.path("lines")) {
            BigDecimal q = RemoteServices.dec(l.path("pickedQuantity"));
            String item = text(l, "itemCode");
            if (q == null || item == null || !l.path("outboundLineId").canConvertToLong() || !l.path("lineNumber").canConvertToInt()) {
                return null;
            }
            if (q.signum() <= 0) {
                continue; // nothing of it was picked: not in the shipment
            }
            String uom = text(l, "baseUomCode");
            ls.add(new LineIn(l.path("outboundLineId").asLong(), l.path("lineNumber").asInt(), item.toUpperCase(Locale.ROOT), q, uom == null ? "EA" : uom));
        }
        if (ls.isEmpty()) {
            return null;
        }
        List<ToteIn> totes = new ArrayList<>();
        for (JsonNode c : d.path("containers")) {
            String barcode = text(c, "barcode");
            if (barcode == null || !c.path("containerId").canConvertToLong()) {
                return null;
            }
            Map<Long, BigDecimal> contents = new LinkedHashMap<>();
            for (JsonNode x : c.path("lines")) {
                BigDecimal q = RemoteServices.dec(x.path("quantity"));
                if (q != null && x.path("outboundLineId").canConvertToLong()) {
                    contents.merge(x.path("outboundLineId").asLong(), q, BigDecimal::add);
                }
            }
            totes.add(new ToteIn(c.path("containerId").asLong(), barcode.toUpperCase(Locale.ROOT), contents));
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
            if (shipTo.isEmpty()) {
                shipTo = null;
            }
        }
        Instant shipBy = null;
        String p = text(d, "shipBy");
        if (p != null) {
            try {
                shipBy = Instant.parse(p);
            } catch (RuntimeException ignored) {
                // not a timestamp: no ship-by date
            }
        }
        String order = text(d, "orderNumber");
        String fulfillment = text(d, "fulfillmentNumber");
        return new Staged(d.path("outboundId").asLong(), outbound, order == null ? "-" : order, fulfillment == null ? "-" : fulfillment, facility, owner,
                text(d, "customerCode"), text(d, "serviceLevel"), shipBy, shipTo, ls, totes);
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
