package com.rollingstone.scm.ordermanagement.engine;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.ordermanagement.change.BusinessAudit;
import com.rollingstone.scm.ordermanagement.change.ChangeRecorder;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderStatusHistory;

/**
 * Writes what happened: order status history rows (append-only) and, through {@link ChangeRecorder}, one
 * business_audit row and one outbox event per change. Callers flush the changed row first, so its version makes the
 * event unique.
 */
@Component
public class OrderJournal {

    private final ChangeRecorder recorder;
    private final OrderStatusHistory.Repository history;

    public OrderJournal(ChangeRecorder recorder, OrderStatusHistory.Repository history) {
        this.recorder = recorder;
        this.history = history;
    }

    /** A history row when the status changed (from != to); nothing otherwise. */
    public void orderStatus(CommandRunner.Ctx ctx, OrderHeader o, String from, String reason, String comment) {
        if (from != null && from.equals(o.getStatus().name())) {
            return;
        }
        OrderStatusHistory h = new OrderStatusHistory(ctx.tenantId(), o.getId(), from, o.getStatus().name(), ctx.now(), reason,
                comment == null ? null : comment.length() > 1000 ? comment.substring(0, 1000) : comment);
        h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        history.save(h);
    }

    /**
     * One audit row + one outbox event. {@code aggregate} (Order, FulfillmentOrder, InventoryCommand ...) + id +
     * version + eventType must be unique: flush the row before calling.
     */
    public void event(String tenantId, String aggregate, long id, long version, String key, String eventType, BusinessAudit.Operation op,
                      String action, String status, String comment, Map<String, Object> data) {
        recorder.recordOrder(tenantId, aggregate.toUpperCase(), id, key, aggregate, version, eventType, op, action, status, null, comment, data);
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
}
