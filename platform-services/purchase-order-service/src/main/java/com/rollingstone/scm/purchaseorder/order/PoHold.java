package com.rollingstone.scm.purchaseorder.order;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * A hold on an order (quality, finance, supplier, compliance ...): while one is active the order is not approved,
 * issued, changed or received.
 */
@Entity
@Table(name = "po_hold")
public class PoHold extends GovernedEntity {

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "hold_type", nullable = false, updatable = false, length = 64)
    private String holdType;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "placed_at", nullable = false, updatable = false)
    private Instant placedAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    @Column(name = "released_by", length = 200)
    private String releasedBy;

    protected PoHold() {
    }

    public PoHold(String tenantId, Long poId, String holdType, String reasonCode, Instant placedAt) {
        super(tenantId);
        this.poId = poId;
        this.holdType = holdType;
        this.reasonCode = reasonCode;
        this.placedAt = placedAt;
    }

    public Long getPoId() { return poId; }
    public String getHoldType() { return holdType; }
    public String getReasonCode() { return reasonCode; }
    public Instant getPlacedAt() { return placedAt; }
    public Instant getReleasedAt() { return releasedAt; }
    public void setReleasedAt(Instant releasedAt) { this.releasedAt = releasedAt; }
    public String getReleasedBy() { return releasedBy; }
    public void setReleasedBy(String releasedBy) { this.releasedBy = releasedBy; }

    public boolean active() { return releasedAt == null; }

    public interface Repository extends GovernedRepository<PoHold> {
        List<PoHold> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);

        long countByTenantIdAndPoIdAndReleasedAtIsNull(String tenantId, Long poId);

        long countByTenantIdAndReleasedAtIsNull(String tenantId);
    }
}
