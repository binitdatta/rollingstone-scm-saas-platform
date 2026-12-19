package com.rollingstone.scm.inbound.receiving;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * A difference found at receiving: SHORTAGE (less than expected when the order closed), OVERAGE (more, within the
 * purchase order's tolerance) or DAMAGE (rejected at the dock). A supervisor resolves or waives it.
 */
@Entity
@Table(name = "receipt_discrepancy")
public class ReceiptDiscrepancy extends GovernedEntity {

    public enum Type { SHORTAGE, OVERAGE, DAMAGE }

    public enum Status { OPEN, INVESTIGATING, RESOLVED, WAIVED }

    @Column(name = "receipt_line_id", nullable = false, updatable = false)
    private Long receiptLineId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "discrepancy_type", nullable = false, updatable = false, length = 64)
    private Type discrepancyType;

    @Column(name = "expected_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal expectedQty;

    @Column(name = "actual_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal actualQty;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "resolution_code", length = 64)
    private String resolutionCode;

    protected ReceiptDiscrepancy() {
    }

    public ReceiptDiscrepancy(String tenantId, Long receiptLineId, Type discrepancyType, BigDecimal expectedQty, BigDecimal actualQty) {
        super(tenantId);
        this.receiptLineId = receiptLineId;
        this.discrepancyType = discrepancyType;
        this.expectedQty = expectedQty;
        this.actualQty = actualQty;
    }

    public Long getReceiptLineId() { return receiptLineId; }
    public Type getDiscrepancyType() { return discrepancyType; }
    public BigDecimal getExpectedQty() { return expectedQty; }
    public void setExpectedQty(BigDecimal expectedQty) { this.expectedQty = expectedQty; }
    public BigDecimal getActualQty() { return actualQty; }
    public void setActualQty(BigDecimal actualQty) { this.actualQty = actualQty; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getResolutionCode() { return resolutionCode; }
    public void setResolutionCode(String resolutionCode) { this.resolutionCode = resolutionCode; }

    public interface Repository extends GovernedRepository<ReceiptDiscrepancy> {
        List<ReceiptDiscrepancy> findByTenantIdAndReceiptLineIdIn(String tenantId, Collection<Long> receiptLineIds);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @Query("select e from ReceiptDiscrepancy e where e.tenantId = :tenantId and (:status is null or e.status = :status)")
        Page<ReceiptDiscrepancy> search(@Param("tenantId") String tenantId, @Param("status") Status status, Pageable pageable);
    }
}
