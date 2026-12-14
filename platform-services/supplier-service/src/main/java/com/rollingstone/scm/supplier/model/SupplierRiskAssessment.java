package com.rollingstone.scm.supplier.model;

import java.math.BigDecimal;
import java.time.Instant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** An operational and compliance risk assessment of a supplier: level, score and findings. */
@Entity
@Table(name = "supplier_risk_assessment")
public class SupplierRiskAssessment extends GovernedEntity {

    public enum RiskLevel { LOW, MEDIUM, HIGH, CRITICAL }

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "assessed_at", nullable = false)
    private Instant assessedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "risk_level", nullable = false)
    private RiskLevel riskLevel;

    @Column(name = "score", precision = 5, scale = 2)
    private BigDecimal score;

    @Column(name = "assessor_subject", nullable = false)
    private String assessorSubject;

    @Column(name = "findings", columnDefinition = "text")
    private String findings;

    protected SupplierRiskAssessment() {
    }

    public SupplierRiskAssessment(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, Instant assessedAt, RiskLevel riskLevel, BigDecimal score, String findings) {
        this.supplierId = supplierId;
        this.assessedAt = assessedAt;
        this.riskLevel = riskLevel;
        this.score = score;
        this.findings = findings;
    }

    public void assessor(String subject) {
        this.assessorSubject = subject;
    }

    public Long getSupplierId() { return supplierId; }
    public Instant getAssessedAt() { return assessedAt; }
    public RiskLevel getRiskLevel() { return riskLevel; }
    public BigDecimal getScore() { return score; }
    public String getAssessorSubject() { return assessorSubject; }
    public String getFindings() { return findings; }

    public interface Repository extends GovernedRepository<SupplierRiskAssessment> {
        java.util.List<SupplierRiskAssessment> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
    }
}
