package com.rollingstone.scm.purchaseorder.model;

import java.math.BigDecimal;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * A kind of purchase order (STANDARD, REPLENISHMENT, SPOT, SAMPLE ...) and the rules orders of that kind follow:
 * whether they need approval, above which grand total a second approval by a procurement manager is needed, and how
 * far receipts may differ from the ordered quantity. Copied from the platform template into every tenant.
 */
@Entity
@Table(name = "purchase_order_type")
public class PurchaseOrderType extends GovernedEntity {

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "requires_approval", nullable = false, columnDefinition = "tinyint unsigned")
    private boolean requiresApproval;

    @Column(name = "allow_over_receipt", nullable = false, columnDefinition = "tinyint unsigned")
    private boolean allowOverReceipt;

    @Column(name = "approval_threshold", precision = 20, scale = 6)
    private BigDecimal approvalThreshold;

    @Column(name = "over_receipt_pct", nullable = false, precision = 7, scale = 4)
    private BigDecimal overReceiptPct;

    @Column(name = "under_receipt_pct", nullable = false, precision = 7, scale = 4)
    private BigDecimal underReceiptPct;

    protected PurchaseOrderType() {
    }

    public PurchaseOrderType(String tenantId, String code) {
        super(tenantId);
        this.code = code;
    }

    public String getCode() { return code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public boolean isRequiresApproval() { return requiresApproval; }
    public void setRequiresApproval(boolean requiresApproval) { this.requiresApproval = requiresApproval; }
    public boolean isAllowOverReceipt() { return allowOverReceipt; }
    public void setAllowOverReceipt(boolean allowOverReceipt) { this.allowOverReceipt = allowOverReceipt; }
    public BigDecimal getApprovalThreshold() { return approvalThreshold; }
    public void setApprovalThreshold(BigDecimal approvalThreshold) { this.approvalThreshold = approvalThreshold; }
    public BigDecimal getOverReceiptPct() { return overReceiptPct; }
    public void setOverReceiptPct(BigDecimal overReceiptPct) { this.overReceiptPct = overReceiptPct; }
    public BigDecimal getUnderReceiptPct() { return underReceiptPct; }
    public void setUnderReceiptPct(BigDecimal underReceiptPct) { this.underReceiptPct = underReceiptPct; }

    public interface Repository extends GovernedRepository<PurchaseOrderType> {
        Optional<PurchaseOrderType> findByTenantIdAndCode(String tenantId, String code);

        boolean existsByTenantIdAndCode(String tenantId, String code);

        @Query("select e from PurchaseOrderType e where e.tenantId = :tenantId and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.code) like :q or lower(e.name) like :q)")
        Page<PurchaseOrderType> search(@Param("tenantId") String tenantId, @Param("status") GovernedEntity.Lifecycle status,
                                       @Param("q") String q, Pageable pageable);
    }
}
