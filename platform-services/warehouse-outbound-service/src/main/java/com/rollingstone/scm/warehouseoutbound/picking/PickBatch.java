package com.rollingstone.scm.warehouseoutbound.picking;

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
 * A group of pick work of a run (one per run for DISCRETE picking; zones later).
 */
@Entity
@Table(name = "pick_batch", catalog = "scm_picking_db")
public class PickBatch extends GovernedEntity {

    public enum Status { OPEN, IN_PROGRESS, COMPLETED, CANCELLED }

    @Column(name = "run_id", nullable = false, updatable = false)
    private Long runId;

    @Column(name = "batch_number", nullable = false, updatable = false, length = 100)
    private String batchNumber;

    @Column(name = "zone_ref", updatable = false, length = 64)
    private String zoneRef;

    @Column(name = "priority", nullable = false)
    private Integer priority;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected PickBatch() {
    }

    public PickBatch(String tenantId, Long runId, String batchNumber, String zoneRef) {
        super(tenantId);
        this.runId = runId;
        this.batchNumber = batchNumber;
        this.zoneRef = zoneRef;
    }

    public Long getRunId() { return runId; }
    public String getBatchNumber() { return batchNumber; }
    public String getZoneRef() { return zoneRef; }
    public Integer getPriority() { return priority; }
    public void setPriority(Integer priority) { this.priority = priority; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<PickBatch> {
        List<PickBatch> findByTenantIdAndRunIdOrderById(String tenantId, Long runId);
    }
}
