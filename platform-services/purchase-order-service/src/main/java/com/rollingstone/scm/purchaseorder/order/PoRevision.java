package com.rollingstone.scm.purchaseorder.order;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * What the supplier received at an issue: the whole order as JSON and its SHA-256. Append-only (V3 triggers).
 */
@Entity
@Table(name = "po_revision")
public class PoRevision extends GovernedEntity {

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "revision_number", nullable = false, updatable = false)
    private Integer revisionNumber;

    @Column(name = "revision_reason", nullable = false, updatable = false, length = 64)
    private String revisionReason;

    @Column(name = "changed_by_subject", nullable = false, updatable = false, length = 200)
    private String changedBySubject;

    @Column(name = "issued_at", updatable = false)
    private Instant issuedAt;

    @Column(name = "snapshot_json", nullable = false, updatable = false, columnDefinition = "json")
    private String snapshotJson;

    @Column(name = "snapshot_sha256", nullable = false, updatable = false, columnDefinition = "binary(32)", length = 32)
    private byte[] snapshotSha256;

    protected PoRevision() {
    }

    public PoRevision(String tenantId, Long poId, Integer revisionNumber, String revisionReason, String changedBySubject, Instant issuedAt, String snapshotJson, byte[] snapshotSha256) {
        super(tenantId);
        this.poId = poId;
        this.revisionNumber = revisionNumber;
        this.revisionReason = revisionReason;
        this.changedBySubject = changedBySubject;
        this.issuedAt = issuedAt;
        this.snapshotJson = snapshotJson;
        this.snapshotSha256 = snapshotSha256;
    }

    public Long getPoId() { return poId; }
    public Integer getRevisionNumber() { return revisionNumber; }
    public String getRevisionReason() { return revisionReason; }
    public String getChangedBySubject() { return changedBySubject; }
    public Instant getIssuedAt() { return issuedAt; }
    public String getSnapshotJson() { return snapshotJson; }
    public byte[] getSnapshotSha256() { return snapshotSha256; }

    public interface Repository extends GovernedRepository<PoRevision> {
        List<PoRevision> findByTenantIdAndPoIdOrderByRevisionNumber(String tenantId, Long poId);

        Optional<PoRevision> findByTenantIdAndPoIdAndRevisionNumber(String tenantId, Long poId, Integer revisionNumber);
    }
}
