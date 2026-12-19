package com.rollingstone.scm.inbound.receiving;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * Every status change of a receipt (append-only).
 */
@Entity
@Table(name = "receipt_status_history")
public class ReceiptStatusHistory extends GovernedEntity {

    @Column(name = "receipt_id", nullable = false, updatable = false)
    private Long receiptId;

    @Column(name = "from_status", updatable = false, length = 64)
    private String fromStatus;

    @Column(name = "to_status", nullable = false, updatable = false, length = 64)
    private String toStatus;

    @Column(name = "changed_at", nullable = false, updatable = false)
    private Instant changedAt;

    @Column(name = "reason_code", updatable = false, length = 64)
    private String reasonCode;

    protected ReceiptStatusHistory() {
    }

    public ReceiptStatusHistory(String tenantId, Long receiptId, String fromStatus, String toStatus, Instant changedAt, String reasonCode) {
        super(tenantId);
        this.receiptId = receiptId;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.changedAt = changedAt;
        this.reasonCode = reasonCode;
    }

    public Long getReceiptId() { return receiptId; }
    public String getFromStatus() { return fromStatus; }
    public String getToStatus() { return toStatus; }
    public Instant getChangedAt() { return changedAt; }
    public String getReasonCode() { return reasonCode; }

    public interface Repository extends GovernedRepository<ReceiptStatusHistory> {
        List<ReceiptStatusHistory> findByTenantIdAndReceiptIdOrderById(String tenantId, Long receiptId);
    }
}
