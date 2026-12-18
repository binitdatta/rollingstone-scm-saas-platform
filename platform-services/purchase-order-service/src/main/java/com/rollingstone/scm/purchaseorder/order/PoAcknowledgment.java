package com.rollingstone.scm.purchaseorder.order;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * The supplier's answer to an issued revision: accepted, partly accepted, rejected, or a proposed change.
 */
@Entity
@Table(name = "po_acknowledgment")
public class PoAcknowledgment extends GovernedEntity {

    public enum Status { ACCEPTED, REJECTED, CHANGE_PROPOSED, PARTIAL }

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "revision_number", nullable = false, updatable = false)
    private Integer revisionNumber;

    @Column(name = "ack_reference", nullable = false, updatable = false, length = 64)
    private String ackReference;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "ack_status", nullable = false, updatable = false, length = 64)
    private Status ackStatus;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @Column(name = "source_system", nullable = false, updatable = false, length = 64)
    private String sourceSystem;

    protected PoAcknowledgment() {
    }

    public PoAcknowledgment(String tenantId, Long poId, Integer revisionNumber, String ackReference, Status ackStatus, Instant receivedAt, String sourceSystem) {
        super(tenantId);
        this.poId = poId;
        this.revisionNumber = revisionNumber;
        this.ackReference = ackReference;
        this.ackStatus = ackStatus;
        this.receivedAt = receivedAt;
        this.sourceSystem = sourceSystem;
    }

    public Long getPoId() { return poId; }
    public Integer getRevisionNumber() { return revisionNumber; }
    public String getAckReference() { return ackReference; }
    public Status getAckStatus() { return ackStatus; }
    public Instant getReceivedAt() { return receivedAt; }
    public String getSourceSystem() { return sourceSystem; }

    public interface Repository extends GovernedRepository<PoAcknowledgment> {
        List<PoAcknowledgment> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);

        boolean existsByTenantIdAndPoIdAndSourceSystemAndAckReference(String tenantId, Long poId, String sourceSystem, String ackReference);
    }
}
