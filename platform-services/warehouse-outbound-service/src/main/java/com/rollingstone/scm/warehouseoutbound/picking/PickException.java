package com.rollingstone.scm.warehouseoutbound.picking;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * Something on pick work a supervisor must look at (inventory refused an issue or a release ...). OPEN until
 * RESOLVED.
 */
@Entity
@Table(name = "pick_exception", catalog = "scm_picking_db")
public class PickException extends GovernedEntity {

    public enum Status { OPEN, RESOLVED }

    @Column(name = "work_id", nullable = false, updatable = false)
    private Long workId;

    @Column(name = "pick_line_id", updatable = false)
    private Long pickLineId;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "detail", nullable = false, length = 1000)
    private String detail;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    protected PickException() {
    }

    public PickException(String tenantId, Long workId, Long pickLineId, String reasonCode) {
        super(tenantId);
        this.workId = workId;
        this.pickLineId = pickLineId;
        this.reasonCode = reasonCode;
    }

    public Long getWorkId() { return workId; }
    public Long getPickLineId() { return pickLineId; }
    public String getReasonCode() { return reasonCode; }
    public String getDetail() { return detail; }
    public void setDetail(String detail) { this.detail = detail; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }

    public interface Repository extends GovernedRepository<PickException> {
        List<PickException> findByTenantIdAndWorkIdInOrderById(String tenantId, Collection<Long> workIds);

        List<PickException> findByTenantIdAndPickLineIdAndStatus(String tenantId, Long pickLineId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);
    }
}
