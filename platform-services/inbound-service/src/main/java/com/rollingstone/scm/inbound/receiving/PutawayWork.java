package com.rollingstone.scm.inbound.receiving;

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

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * Move the accepted stock of one receipt line from the receiving location to storage. WAITING_STOCK until inventory
 * confirmed the receipt (balance_ref = the inventory balance to move from), then OPEN; confirmations move it.
 */
@Entity
@Table(name = "putaway_work")
public class PutawayWork extends GovernedEntity {

    public enum Status { WAITING_STOCK, OPEN, IN_PROGRESS, COMPLETED, CANCELLED }

    @Column(name = "receipt_id", nullable = false, updatable = false)
    private Long receiptId;

    @Column(name = "plan_id", nullable = false, updatable = false)
    private Long planId;

    @Column(name = "receipt_line_id", nullable = false, updatable = false)
    private Long receiptLineId;

    @Column(name = "hu_id")
    private Long huId;

    @Column(name = "source_location_ref", nullable = false, length = 64)
    private String sourceLocationRef;

    @Column(name = "destination_location_ref", length = 64)
    private String destinationLocationRef;

    @Column(name = "planned_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal plannedQty;

    @Column(name = "confirmed_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal confirmedQty;

    @Column(name = "uom_code", length = 64)
    private String uomCode;

    @Column(name = "task_ref")
    private Long taskRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "work_number", nullable = false, updatable = false, length = 64)
    private String workNumber;

    @Column(name = "balance_ref")
    private Long balanceRef;

    protected PutawayWork() {
    }

    public PutawayWork(String tenantId, Long receiptId, Long planId, Long receiptLineId, String workNumber) {
        super(tenantId);
        this.receiptId = receiptId;
        this.planId = planId;
        this.receiptLineId = receiptLineId;
        this.workNumber = workNumber;
    }

    public Long getReceiptId() { return receiptId; }
    public Long getPlanId() { return planId; }
    public Long getReceiptLineId() { return receiptLineId; }
    public Long getHuId() { return huId; }
    public void setHuId(Long huId) { this.huId = huId; }
    public String getSourceLocationRef() { return sourceLocationRef; }
    public void setSourceLocationRef(String sourceLocationRef) { this.sourceLocationRef = sourceLocationRef; }
    public String getDestinationLocationRef() { return destinationLocationRef; }
    public void setDestinationLocationRef(String destinationLocationRef) { this.destinationLocationRef = destinationLocationRef; }
    public BigDecimal getPlannedQty() { return plannedQty; }
    public void setPlannedQty(BigDecimal plannedQty) { this.plannedQty = plannedQty; }
    public BigDecimal getConfirmedQty() { return confirmedQty; }
    public void setConfirmedQty(BigDecimal confirmedQty) { this.confirmedQty = confirmedQty; }
    public String getUomCode() { return uomCode; }
    public void setUomCode(String uomCode) { this.uomCode = uomCode; }
    public Long getTaskRef() { return taskRef; }
    public void setTaskRef(Long taskRef) { this.taskRef = taskRef; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getWorkNumber() { return workNumber; }
    public Long getBalanceRef() { return balanceRef; }
    public void setBalanceRef(Long balanceRef) { this.balanceRef = balanceRef; }

    public interface Repository extends GovernedRepository<PutawayWork> {
        Optional<PutawayWork> findByTenantIdAndWorkNumber(String tenantId, String workNumber);

        Optional<PutawayWork> findByTenantIdAndReceiptLineId(String tenantId, Long receiptLineId);

        List<PutawayWork> findByTenantIdAndReceiptIdOrderById(String tenantId, Long receiptId);

        List<PutawayWork> findByTenantIdAndPlanId(String tenantId, Long planId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from PutawayWork e where e.id = :id")
        PutawayWork lockById(@Param("id") Long id);
        @Query("select e from PutawayWork e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:q is null or lower(e.workNumber) like :q)")
        Page<PutawayWork> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("q") String q, Pageable pageable);
    }
}
