package com.rollingstone.scm.warehouseoutbound.picking;

import java.time.Instant;
import java.util.Collection;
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

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * What a picker does at one source location: its pick lines, walked in sequence_no order. OPEN -> ASSIGNED (claimed
 * by worker_subject) -> IN_PROGRESS -> COMPLETED (every line picked or short); CANCELLED.
 */
@Entity
@Table(name = "pick_work", catalog = "scm_picking_db")
public class PickWork extends GovernedEntity {

    public enum Status { OPEN, ASSIGNED, IN_PROGRESS, COMPLETED, CANCELLED }

    @Column(name = "batch_id", nullable = false, updatable = false)
    private Long batchId;

    @Column(name = "task_ref")
    private Long taskRef;

    @Column(name = "work_number", nullable = false, updatable = false, length = 100)
    private String workNumber;

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "sequence_no", nullable = false, updatable = false)
    private Integer sequenceNo;

    @Column(name = "worker_subject", length = 255)
    private String workerSubject;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "source_location_ref", nullable = false, updatable = false, length = 64)
    private String sourceLocationRef;

    @Column(name = "priority", nullable = false)
    private Integer priority;

    @Column(name = "assigned_at")
    private Instant assignedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    protected PickWork() {
    }

    public PickWork(String tenantId, Long batchId, String workNumber, String facilityRef, Integer sequenceNo, String sourceLocationRef) {
        super(tenantId);
        this.batchId = batchId;
        this.workNumber = workNumber;
        this.facilityRef = facilityRef;
        this.sequenceNo = sequenceNo;
        this.sourceLocationRef = sourceLocationRef;
    }

    public Long getBatchId() { return batchId; }
    public Long getTaskRef() { return taskRef; }
    public void setTaskRef(Long taskRef) { this.taskRef = taskRef; }
    public String getWorkNumber() { return workNumber; }
    public String getFacilityRef() { return facilityRef; }
    public Integer getSequenceNo() { return sequenceNo; }
    public String getWorkerSubject() { return workerSubject; }
    public void setWorkerSubject(String workerSubject) { this.workerSubject = workerSubject; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getSourceLocationRef() { return sourceLocationRef; }
    public Integer getPriority() { return priority; }
    public void setPriority(Integer priority) { this.priority = priority; }
    public Instant getAssignedAt() { return assignedAt; }
    public void setAssignedAt(Instant assignedAt) { this.assignedAt = assignedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }

    public interface Repository extends GovernedRepository<PickWork> {
        Optional<PickWork> findByTenantIdAndWorkNumber(String tenantId, String workNumber);

        List<PickWork> findByTenantIdAndBatchIdInOrderBySequenceNo(String tenantId, Collection<Long> batchIds);

        long countByTenantIdAndFacilityRefAndStatus(String tenantId, String facilityRef, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from PickWork e where e.id = :id")
        PickWork lockById(@Param("id") Long id);
        /** The work still to do first, most urgent first; then what is finished, newest first. */
        @Query("select e from PickWork e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:facility is null or e.facilityRef = :facility) and (:worker is null or e.workerSubject = :worker) and (:q is null or lower(e.workNumber) like :q or lower(e.sourceLocationRef) like :q) "
                + "order by case when e.completedAt is not null or e.status in (COMPLETED, CANCELLED) then 1 else 0 end, e.completedAt desc, e.priority, e.id")
        Page<PickWork> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("facility") String facility, @Param("worker") String worker, @Param("q") String q, Pageable pageable);
    }
}
