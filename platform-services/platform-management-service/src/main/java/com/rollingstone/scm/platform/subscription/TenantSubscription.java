package com.rollingstone.scm.platform.subscription;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/** A tenant's commercial subscription to a plan over a period (SaaS-006). */
@Entity
@Table(name = "tenant_subscription")
public class TenantSubscription {

    public enum Status { TRIAL, ACTIVE, EXPIRED, CANCELLED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "subscription_id")
    private Long id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private Long tenantId;

    @Column(name = "plan_id", nullable = false)
    private Long planId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "starts_at", nullable = false)
    private Instant startsAt;

    @Column(name = "ends_at")
    private Instant endsAt;

    @Column(name = "external_contract_ref", length = 128)
    private String externalContractRef;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    protected TenantSubscription() {
    }

    public TenantSubscription(Long tenantId, Long planId, Status status, Instant startsAt, Instant endsAt,
                              String externalContractRef) {
        this.tenantId = tenantId;
        this.planId = planId;
        this.status = status;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.externalContractRef = externalContractRef;
    }

    public void update(Long planId, Status status, Instant startsAt, Instant endsAt, String externalContractRef) {
        this.planId = planId;
        this.status = status;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.externalContractRef = externalContractRef;
    }

    /** In force right now: TRIAL or ACTIVE and inside its period. */
    public boolean isInForceAt(Instant now) {
        return (status == Status.TRIAL || status == Status.ACTIVE) && !startsAt.isAfter(now)
                && (endsAt == null || endsAt.isAfter(now));
    }

    public Long getId() { return id; }
    public Long getTenantId() { return tenantId; }
    public Long getPlanId() { return planId; }
    public Status getStatus() { return status; }
    public Instant getStartsAt() { return startsAt; }
    public Instant getEndsAt() { return endsAt; }
    public String getExternalContractRef() { return externalContractRef; }
    public Long getRowVersion() { return rowVersion; }
}
