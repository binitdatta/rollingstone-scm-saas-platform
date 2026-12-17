package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;

/** A customer's consent decision for a purpose (marketing e-mail, profiling...). The latest ACTIVE one counts. */
@Entity
@Table(name = "customer_consent")
public class CustomerConsent extends GovernedEntity {

    public enum Decision { GRANTED, WITHDRAWN }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "purpose_code", nullable = false)
    private String purposeCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision", nullable = false)
    private Decision decision;

    @Column(name = "recorded_at", nullable = false)
    private Instant recordedAt;

    @Column(name = "policy_version", nullable = false)
    private String policyVersion;

    @Column(name = "evidence_ref")
    private String evidenceRef;

    protected CustomerConsent() {
    }

    public CustomerConsent(String tenantId) {
        super(tenantId);
    }

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getPurposeCode() { return purposeCode; }
    public void setPurposeCode(String purposeCode) { this.purposeCode = purposeCode; }
    public Decision getDecision() { return decision; }
    public void setDecision(Decision decision) { this.decision = decision; }
    public Instant getRecordedAt() { return recordedAt; }
    public void setRecordedAt(Instant recordedAt) { this.recordedAt = recordedAt; }
    public String getPolicyVersion() { return policyVersion; }
    public void setPolicyVersion(String policyVersion) { this.policyVersion = policyVersion; }
    public String getEvidenceRef() { return evidenceRef; }
    public void setEvidenceRef(String evidenceRef) { this.evidenceRef = evidenceRef; }

    public interface Repository extends GovernedRepository<CustomerConsent> {
        java.util.List<CustomerConsent> findByTenantIdAndCustomerId(String tenantId, Long customerId);
    }
}
