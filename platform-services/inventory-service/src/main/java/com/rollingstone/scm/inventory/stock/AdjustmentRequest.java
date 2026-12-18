package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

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

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/**
 * A request to correct the on-hand quantity of a balance (found, lost, damaged beyond use, count variance). Stock only
 * changes when a second person approves it ({@link AdjustmentApproval}); a rejected request changes nothing.
 */
@Entity
@Table(name = "adjustment_request")
public class AdjustmentRequest extends GovernedEntity {

    public enum Status { PENDING_APPROVAL, APPROVED, REJECTED }

    @Column(name = "balance_id", nullable = false, updatable = false)
    private Long balanceId;

    @Column(name = "adjustment_number", nullable = false, updatable = false, length = 64)
    private String adjustmentNumber;

    @Column(name = "quantity_delta", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantityDelta;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "requested_by", nullable = false, updatable = false, length = 200)
    private String requestedBy;

    protected AdjustmentRequest() {
    }

    public AdjustmentRequest(String tenantId, Long balanceId, String adjustmentNumber, BigDecimal quantityDelta, String reasonCode,
                             String requestedBy) {
        super(tenantId);
        this.balanceId = balanceId;
        this.adjustmentNumber = adjustmentNumber;
        this.quantityDelta = quantityDelta;
        this.reasonCode = reasonCode;
        this.requestedBy = requestedBy;
        this.status = Status.PENDING_APPROVAL;
    }

    public Long getBalanceId() { return balanceId; }
    public String getAdjustmentNumber() { return adjustmentNumber; }
    public BigDecimal getQuantityDelta() { return quantityDelta; }
    public String getReasonCode() { return reasonCode; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getRequestedBy() { return requestedBy; }

    public interface Repository extends GovernedRepository<AdjustmentRequest> {
        Optional<AdjustmentRequest> findByTenantIdAndAdjustmentNumber(String tenantId, String adjustmentNumber);

        @Query("""
                select a from AdjustmentRequest a where a.tenantId = :tenantId and (:status is null or a.status = :status)
                  and (:q is null or lower(a.adjustmentNumber) like :q or lower(a.reasonCode) like :q or lower(a.requestedBy) like :q)
                order by a.id desc""")
        Page<AdjustmentRequest> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("q") String q,
                                       Pageable pageable);

        long countByTenantIdAndStatus(String tenantId, Status status);

        List<AdjustmentRequest> findByTenantIdAndBalanceIdAndStatus(String tenantId, Long balanceId, Status status);
    }
}
