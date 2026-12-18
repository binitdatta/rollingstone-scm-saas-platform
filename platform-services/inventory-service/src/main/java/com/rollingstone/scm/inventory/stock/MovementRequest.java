package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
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
 * An instruction to move stock from a balance to another location (and optionally onto a handling unit), e.g. a
 * putaway or replenishment task. Stock only moves when it is confirmed (scanned at the destination), possibly in
 * several confirmations; until then it stays where it was.
 */
@Entity
@Table(name = "movement_request")
public class MovementRequest extends GovernedEntity {

    public enum Status { OPEN, PARTIALLY_CONFIRMED, COMPLETED, CANCELLED }

    @Column(name = "movement_number", nullable = false, updatable = false, length = 64)
    private String movementNumber;

    @Column(name = "source_balance_id", nullable = false, updatable = false)
    private Long sourceBalanceId;

    @Column(name = "destination_location_ref", nullable = false, updatable = false, length = 64)
    private String destinationLocationRef;

    @Column(name = "destination_hu_id", updatable = false)
    private Long destinationHuId;

    @Column(name = "requested_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal requestedQty;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "task_ref", updatable = false, length = 64)
    private String taskRef;

    protected MovementRequest() {
    }

    public MovementRequest(String tenantId, String movementNumber, Long sourceBalanceId, String destinationLocationRef, Long destinationHuId,
                           BigDecimal requestedQty, String taskRef) {
        super(tenantId);
        this.movementNumber = movementNumber;
        this.sourceBalanceId = sourceBalanceId;
        this.destinationLocationRef = destinationLocationRef;
        this.destinationHuId = destinationHuId;
        this.requestedQty = requestedQty;
        this.taskRef = taskRef;
        this.status = Status.OPEN;
    }

    public String getMovementNumber() { return movementNumber; }
    public Long getSourceBalanceId() { return sourceBalanceId; }
    public String getDestinationLocationRef() { return destinationLocationRef; }
    public Long getDestinationHuId() { return destinationHuId; }
    public BigDecimal getRequestedQty() { return requestedQty; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getTaskRef() { return taskRef; }

    public interface Repository extends GovernedRepository<MovementRequest> {
        Optional<MovementRequest> findByTenantIdAndMovementNumber(String tenantId, String movementNumber);

        @Query("""
                select m from MovementRequest m where m.tenantId = :tenantId and (:status is null or m.status = :status)
                  and (:q is null or lower(m.movementNumber) like :q or lower(m.destinationLocationRef) like :q or lower(m.taskRef) like :q)
                order by m.id desc""")
        Page<MovementRequest> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("q") String q, Pageable pageable);

        long countByTenantIdAndStatusIn(String tenantId, java.util.List<Status> statuses);
    }
}
