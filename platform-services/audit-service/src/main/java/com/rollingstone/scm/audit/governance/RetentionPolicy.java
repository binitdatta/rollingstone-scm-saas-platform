package com.rollingstone.scm.audit.governance;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.jpa.repository.JpaRepository;

/** How long audit events of one category stay online (MySQL) and in the archive. tenant_id NULL = platform default. */
@Entity
@Table(name = "audit_retention_policy")
public class RetentionPolicy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "policy_id")
    private Long policyId;

    @Column(name = "policy_code", nullable = false, length = 64)
    private String policyCode;

    @Column(name = "tenant_id", columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Column(name = "event_category", nullable = false, length = 32)
    private String eventCategory;

    @Column(name = "online_retention_days", nullable = false, columnDefinition = "int unsigned")
    private Integer onlineRetentionDays;

    @Column(name = "archive_retention_days", nullable = false, columnDefinition = "int unsigned")
    private Integer archiveRetentionDays;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "approved_by", nullable = false, length = 255)
    private String approvedBy;

    @Column(name = "effective_at", nullable = false)
    private Instant effectiveAt;

    protected RetentionPolicy() {
    }

    public RetentionPolicy(String policyCode, String tenantId, String eventCategory, int onlineDays, int archiveDays,
                           String approvedBy, Instant effectiveAt) {
        this.policyCode = policyCode;
        this.tenantId = tenantId;
        this.eventCategory = eventCategory;
        this.onlineRetentionDays = onlineDays;
        this.archiveRetentionDays = archiveDays;
        this.enabled = true;
        this.approvedBy = approvedBy;
        this.effectiveAt = effectiveAt;
    }

    public void setEnabled(boolean enabled, String approvedBy, Instant now) {
        this.enabled = enabled;
        this.approvedBy = approvedBy;
        this.effectiveAt = now;
    }

    public Long getPolicyId() { return policyId; }
    public String getPolicyCode() { return policyCode; }
    public String getTenantId() { return tenantId; }
    public String getEventCategory() { return eventCategory; }
    public Integer getOnlineRetentionDays() { return onlineRetentionDays; }
    public Integer getArchiveRetentionDays() { return archiveRetentionDays; }
    public boolean isEnabled() { return enabled; }
    public String getApprovedBy() { return approvedBy; }
    public Instant getEffectiveAt() { return effectiveAt; }

    public interface Repository extends JpaRepository<RetentionPolicy, Long> {
        Optional<RetentionPolicy> findByPolicyCode(String policyCode);

        boolean existsByPolicyCode(String policyCode);

        List<RetentionPolicy> findAllByOrderByTenantIdAscEventCategoryAscPolicyCodeAsc();

        boolean existsByTenantIdAndEventCategoryAndEnabledTrue(String tenantId, String eventCategory);

        boolean existsByTenantIdIsNullAndEventCategoryAndEnabledTrue(String eventCategory);
    }
}
