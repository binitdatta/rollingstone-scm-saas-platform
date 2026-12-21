package com.rollingstone.scm.warehouseoutbound.engine;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouseoutbound.change.BusinessAudit;
import com.rollingstone.scm.warehouseoutbound.change.ChangeRecorder;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLineStatusHistory;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundOrder;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundStatusHistory;
import com.rollingstone.scm.warehouseoutbound.picking.PickStatusHistory;
import com.rollingstone.scm.warehouseoutbound.picking.PickWork;

/**
 * Writes what happened: status history rows of outbound orders, their lines and pick work (append-only) and, through
 * {@link ChangeRecorder}, one business_audit row and one outbox event per change. Callers flush the changed row first,
 * so its version makes the event unique.
 *
 * <p>Every event order-management needs (accepted, picked, short, shipped) is recorded on the OutboundOrder aggregate:
 * the outbox keys Kafka messages by tenant/aggregate/id, so all events of one outbound order land on one partition and
 * arrive in the order they were written.</p>
 */
@Component
public class OutboundJournal {

    private final ChangeRecorder recorder;
    private final OutboundStatusHistory.Repository orderHistory;
    private final OutboundLineStatusHistory.Repository lineHistory;
    private final PickStatusHistory.Repository workHistory;

    public OutboundJournal(ChangeRecorder recorder, OutboundStatusHistory.Repository orderHistory, OutboundLineStatusHistory.Repository lineHistory,
                           PickStatusHistory.Repository workHistory) {
        this.recorder = recorder;
        this.orderHistory = orderHistory;
        this.lineHistory = lineHistory;
        this.workHistory = workHistory;
    }

    /** A history row when the order's status changed (from != to); nothing otherwise. */
    public void orderStatus(CommandRunner.Ctx ctx, OutboundOrder o, String from, String reason, String comment) {
        if (from != null && from.equals(o.getStatus().name())) {
            return;
        }
        OutboundStatusHistory h = new OutboundStatusHistory(ctx.tenantId(), o.getId(), from, o.getStatus().name(), ctx.now(), cut(reason, 64), cut(comment, 1000));
        h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        orderHistory.save(h);
    }

    /** A history row when a line's status changed. */
    public void lineStatus(CommandRunner.Ctx ctx, OutboundLine l, String from) {
        if (from != null && from.equals(l.getStatus().name())) {
            return;
        }
        OutboundLineStatusHistory h = new OutboundLineStatusHistory(ctx.tenantId(), l.getId(), from, l.getStatus().name(), ctx.now());
        h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        lineHistory.save(h);
    }

    /** A history row when pick work changed status, with who made the change. */
    public void workStatus(CommandRunner.Ctx ctx, PickWork w, String from, String reason) {
        if (from != null && from.equals(w.getStatus().name())) {
            return;
        }
        PickStatusHistory h = new PickStatusHistory(ctx.tenantId(), w.getId(), from, w.getStatus().name(), ctx.now(), cut(ctx.who(), 255), cut(reason, 64));
        h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        workHistory.save(h);
    }

    /**
     * One audit row + one outbox event. {@code aggregate} (OutboundOrder, PickWork, PickInventoryCommand ...) + id +
     * version + eventType must be unique: flush the row before calling.
     */
    public void event(String tenantId, String aggregate, long id, long version, String key, String eventType, BusinessAudit.Operation op,
                      String action, String status, String comment, Map<String, Object> data) {
        recorder.recordOutbound(tenantId, entityType(aggregate), id, key, aggregate, version, eventType, op, action, status, null, comment, data);
    }

    /** OutboundOrder -> OUTBOUND_ORDER (the business_audit entity type). */
    static String entityType(String aggregate) {
        return aggregate.replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase(java.util.Locale.ROOT);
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

    static String cut(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }
}
