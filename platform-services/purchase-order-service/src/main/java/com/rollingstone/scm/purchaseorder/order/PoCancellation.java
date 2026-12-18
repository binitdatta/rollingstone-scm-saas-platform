package com.rollingstone.scm.purchaseorder.order;

import java.math.BigDecimal;
import java.time.Instant;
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

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * A request to cancel part of a line. A procurement manager other than the requester approves it, which applies it
 * at once (status APPLIED: the line's and schedules' cancelled quantity grow), or rejects it.
 */
@Entity
@Table(name = "po_cancellation")
public class PoCancellation extends GovernedEntity {

    public enum Status { REQUESTED, APPROVED, REJECTED, APPLIED }

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "po_line_id", nullable = false, updatable = false)
    private Long poLineId;

    @Column(name = "request_number", nullable = false, updatable = false, length = 64)
    private String requestNumber;

    @Column(name = "requested_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal requestedQty;

    @Column(name = "approved_qty", precision = 20, scale = 6)
    private BigDecimal approvedQty;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "applied_at")
    private Instant appliedAt;

    protected PoCancellation() {
    }

    public PoCancellation(String tenantId, Long poId, Long poLineId, String requestNumber, BigDecimal requestedQty, String reasonCode, Instant requestedAt) {
        super(tenantId);
        this.poId = poId;
        this.poLineId = poLineId;
        this.requestNumber = requestNumber;
        this.requestedQty = requestedQty;
        this.reasonCode = reasonCode;
        this.requestedAt = requestedAt;
    }

    public Long getPoId() { return poId; }
    public Long getPoLineId() { return poLineId; }
    public String getRequestNumber() { return requestNumber; }
    public BigDecimal getRequestedQty() { return requestedQty; }
    public BigDecimal getApprovedQty() { return approvedQty; }
    public void setApprovedQty(BigDecimal approvedQty) { this.approvedQty = approvedQty; }
    public String getReasonCode() { return reasonCode; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getRequestedAt() { return requestedAt; }
    public Instant getAppliedAt() { return appliedAt; }
    public void setAppliedAt(Instant appliedAt) { this.appliedAt = appliedAt; }

    public interface Repository extends GovernedRepository<PoCancellation> {
        List<PoCancellation> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);

        Optional<PoCancellation> findByTenantIdAndRequestNumber(String tenantId, String requestNumber);

        List<PoCancellation> findByTenantIdAndPoLineIdAndStatus(String tenantId, Long poLineId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @Query("select c from PoCancellation c where c.tenantId = :tenantId and (:status is null or c.status = :status) order by c.id desc")
        Page<PoCancellation> search(@Param("tenantId") String tenantId, @Param("status") Status status, Pageable pageable);
    }
}
