package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * How scrapped goods were destroyed. Append-only.
 */
@Entity
@Table(name = "disposal_record", catalog = "scm_returns_db")
public class DisposalRecord extends GovernedEntity {

    @Column(name = "disposition_id", nullable = false, updatable = false)
    private Long dispositionId;

    @Column(name = "disposal_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] disposalUuid;

    @Column(name = "method", nullable = false, updatable = false, length = 64)
    private String method;

    @Column(name = "evidence_ref", updatable = false, length = 255)
    private String evidenceRef;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "disposed_at", nullable = false, updatable = false)
    private Instant disposedAt;

    protected DisposalRecord() {
    }

    public DisposalRecord(String tenantId, Long dispositionId, byte[] disposalUuid, String method, String evidenceRef, BigDecimal quantity, Instant disposedAt) {
        super(tenantId);
        this.dispositionId = dispositionId;
        this.disposalUuid = disposalUuid;
        this.method = method;
        this.evidenceRef = evidenceRef;
        this.quantity = quantity;
        this.disposedAt = disposedAt;
    }

    public Long getDispositionId() { return dispositionId; }
    public byte[] getDisposalUuid() { return disposalUuid; }
    public String getMethod() { return method; }
    public String getEvidenceRef() { return evidenceRef; }
    public BigDecimal getQuantity() { return quantity; }
    public Instant getDisposedAt() { return disposedAt; }

    public interface Repository extends GovernedRepository<DisposalRecord> {
        Optional<DisposalRecord> findByTenantIdAndDispositionId(String tenantId, Long dispositionId);
    }
}
