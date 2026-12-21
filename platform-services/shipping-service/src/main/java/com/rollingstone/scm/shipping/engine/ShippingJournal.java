package com.rollingstone.scm.shipping.engine;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.shipping.change.BusinessAudit;
import com.rollingstone.scm.shipping.change.ChangeRecorder;
import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.shipment.Shipment;
import com.rollingstone.scm.shipping.shipment.ShipmentStatusHistory;

/**
 * Writes what happened: status history rows of shipments (append-only, with who made the change) and, through
 * {@link ChangeRecorder}, one business_audit row and one outbox event per change. Callers flush the changed row first,
 * so its version makes the event unique.
 *
 * <p>Every event warehouse-outbound needs (created, booked, voided, manifested, shipped) is recorded on the Shipment
 * aggregate: the outbox keys Kafka messages by tenant/aggregate/id, so all events of one shipment land on one partition
 * and arrive in the order they were written.</p>
 */
@Component
public class ShippingJournal {

    private final ChangeRecorder recorder;
    private final ShipmentStatusHistory.Repository history;

    public ShippingJournal(ChangeRecorder recorder, ShipmentStatusHistory.Repository history) {
        this.recorder = recorder;
        this.history = history;
    }

    /** A history row when the shipment's status changed (from != to); nothing otherwise. */
    public void shipmentStatus(CommandRunner.Ctx ctx, Shipment s, String from, String reason, String comment) {
        if (from != null && from.equals(s.getStatus().name())) {
            return;
        }
        ShipmentStatusHistory h = new ShipmentStatusHistory(ctx.tenantId(), s.getId(), from, s.getStatus().name(), ctx.now(),
                cut(ctx.who(), 255), cut(reason, 64), cut(comment, 1000));
        h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        history.save(h);
    }

    /**
     * One audit row + one outbox event. {@code aggregate} (Shipment, CarrierManifest) + id + version + eventType must be
     * unique: flush the row before calling.
     */
    public void event(String tenantId, String aggregate, long id, long version, String key, String eventType, BusinessAudit.Operation op,
                      String action, String status, String comment, Map<String, Object> data) {
        recorder.recordShipping(tenantId, entityType(aggregate), id, key, aggregate, version, eventType, op, action, status, null, comment, data);
    }

    /** CarrierManifest -> CARRIER_MANIFEST (the business_audit entity type). */
    static String entityType(String aggregate) {
        return aggregate.replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT);
    }

    public static byte[] bytes(UUID u) {
        return ByteBuffer.allocate(16).putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits()).array();
    }

    public static UUID uuid(byte[] b) {
        ByteBuffer bb = ByteBuffer.wrap(b);
        return new UUID(bb.getLong(), bb.getLong());
    }

    /** 12.000000 -> "12", for messages and event bodies. */
    public static String plain(BigDecimal q) {
        return q == null ? null : q.stripTrailingZeros().toPlainString();
    }

    /** 12.000000 -> 12 (a number in JSON views). */
    public static BigDecimal norm(BigDecimal q) {
        if (q == null) {
            return null;
        }
        BigDecimal s = q.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    static String cut(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }
}
