package com.rollingstone.scm.ordermanagement.returns;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * What the payment provider answered. Append-only.
 */
@Entity
@Table(name = "refund_result", catalog = "scm_returns_db")
public class RefundResult extends GovernedEntity {

    @Column(name = "refund_id", nullable = false, updatable = false)
    private Long refundId;

    @Column(name = "event_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] eventUuid;

    @Column(name = "provider_reference", updatable = false, length = 100)
    private String providerReference;

    @Column(name = "result", nullable = false, updatable = false, length = 64)
    private String result;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected RefundResult() {
    }

    public RefundResult(String tenantId, Long refundId, byte[] eventUuid, String providerReference, String result, Instant occurredAt) {
        super(tenantId);
        this.refundId = refundId;
        this.eventUuid = eventUuid;
        this.providerReference = providerReference;
        this.result = result;
        this.occurredAt = occurredAt;
    }

    public Long getRefundId() { return refundId; }
    public byte[] getEventUuid() { return eventUuid; }
    public String getProviderReference() { return providerReference; }
    public String getResult() { return result; }
    public Instant getOccurredAt() { return occurredAt; }

    public interface Repository extends GovernedRepository<RefundResult> {
        List<RefundResult> findByTenantIdAndRefundIdOrderById(String tenantId, Long refundId);
    }
}
