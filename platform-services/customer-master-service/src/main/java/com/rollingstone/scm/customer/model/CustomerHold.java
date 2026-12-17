package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;

/** A hold on an account (credit, compliance, fraud, operational). Approved = placed; deactivated = released. */
@Entity
@Table(name = "customer_hold")
public class CustomerHold extends GovernedEntity {

    public enum HoldType { CREDIT, COMPLIANCE, FRAUD, OPERATIONAL }

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Enumerated(EnumType.STRING)
    @Column(name = "hold_type", nullable = false)
    private HoldType holdType;

    @Column(name = "reason_code", nullable = false)
    private String reasonCode;

    @Column(name = "placed_at", nullable = false)
    private Instant placedAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    @Column(name = "released_by")
    private String releasedBy;

    protected CustomerHold() {
    }

    public CustomerHold(String tenantId) {
        super(tenantId);
    }

    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public HoldType getHoldType() { return holdType; }
    public void setHoldType(HoldType holdType) { this.holdType = holdType; }
    public String getReasonCode() { return reasonCode; }
    public void setReasonCode(String reasonCode) { this.reasonCode = reasonCode; }
    public Instant getPlacedAt() { return placedAt; }
    public void setPlacedAt(Instant placedAt) { this.placedAt = placedAt; }
    public Instant getReleasedAt() { return releasedAt; }
    public void setReleasedAt(Instant releasedAt) { this.releasedAt = releasedAt; }
    public String getReleasedBy() { return releasedBy; }
    public void setReleasedBy(String releasedBy) { this.releasedBy = releasedBy; }

    public interface Repository extends GovernedRepository<CustomerHold> {
        java.util.List<CustomerHold> findByTenantIdAndAccountId(String tenantId, Long accountId);
    }
}
