package com.rollingstone.scm.inbound.engine;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.inbound.asn.AsnHeader;
import com.rollingstone.scm.inbound.asn.AsnStatusHistory;
import com.rollingstone.scm.inbound.change.BusinessAudit;
import com.rollingstone.scm.inbound.change.ChangeRecorder;
import com.rollingstone.scm.inbound.receiving.Receipt;
import com.rollingstone.scm.inbound.receiving.ReceiptStatusHistory;

/**
 * Writes what happened: status history rows (append-only) and, through {@link ChangeRecorder}, one business_audit row
 * and one outbox event per change. Callers flush the changed row first, so its version makes the event unique.
 */
@Component
public class InboundJournal {

    private final ChangeRecorder recorder;
    private final AsnStatusHistory.Repository asnHistory;
    private final ReceiptStatusHistory.Repository receiptHistory;

    public InboundJournal(ChangeRecorder recorder, AsnStatusHistory.Repository asnHistory, ReceiptStatusHistory.Repository receiptHistory) {
        this.recorder = recorder;
        this.asnHistory = asnHistory;
        this.receiptHistory = receiptHistory;
    }

    public void asnStatus(CommandRunner.Ctx ctx, AsnHeader asn, String from, String reason) {
        AsnStatusHistory h = new AsnStatusHistory(ctx.tenantId(), asn.getId(), from, asn.getStatus().name(), reason, ctx.now());
        h.initialize(com.rollingstone.scm.inbound.model.GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        asnHistory.save(h);
    }

    public void receiptStatus(CommandRunner.Ctx ctx, Receipt r, String from, String reason) {
        ReceiptStatusHistory h = new ReceiptStatusHistory(ctx.tenantId(), r.getId(), from, r.getStatus().name(), ctx.now(), reason);
        h.initialize(com.rollingstone.scm.inbound.model.GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        receiptHistory.save(h);
    }

    /**
     * One audit row + one outbox event. {@code aggregate} (Asn, InboundOrder, Receipt, ReceiptCommand, PutawayWork ...)
     * + id + version + eventType must be unique: flush the row before calling.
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
}
