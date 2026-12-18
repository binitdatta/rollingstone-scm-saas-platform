package com.rollingstone.scm.inventory.stock;

import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/**
 * Count one location (optionally only one item there). OPEN -> COUNTED when results are in; RECOUNT when a supervisor
 * rejects a variance (the next round is counted); CANCELLED with its plan.
 */
@Entity
@Table(name = "count_task")
public class CountTask extends GovernedEntity {

    public enum Status { OPEN, COUNTED, RECOUNT, CANCELLED }

    @Column(name = "plan_id", nullable = false, updatable = false)
    private Long planId;

    @Column(name = "location_ref", nullable = false, updatable = false, length = 64)
    private String locationRef;

    @Column(name = "item_ref", updatable = false, length = 64)
    private String itemRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "task_ref", length = 64)
    private String taskRef;

    protected CountTask() {
    }

    public CountTask(String tenantId, Long planId, String locationRef, String itemRef) {
        super(tenantId);
        this.planId = planId;
        this.locationRef = locationRef;
        this.itemRef = itemRef;
        this.status = Status.OPEN;
    }

    public Long getPlanId() { return planId; }
    public String getLocationRef() { return locationRef; }
    public String getItemRef() { return itemRef; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getTaskRef() { return taskRef; }

    public interface Repository extends GovernedRepository<CountTask> {
        List<CountTask> findByTenantIdAndPlanIdOrderById(String tenantId, Long planId);

        long countByTenantIdAndPlanIdAndStatusIn(String tenantId, Long planId, List<Status> statuses);
    }
}
