package com.rollingstone.scm.inventory.stock;

import java.time.Instant;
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
 * A stock count in a facility: CYCLE (a few locations, routinely), FULL (wall to wall), SPOT (one suspicious place)
 * or BLIND (counters do not see the system quantity). One task per location.
 * PLANNED -> RELEASED (counting may start) -> CLOSED (every task counted and every variance decided) or CANCELLED.
 */
@Entity
@Table(name = "count_plan")
public class CountPlan extends GovernedEntity {

    public enum Status { PLANNED, RELEASED, CLOSED, CANCELLED }

    public static final java.util.List<String> TYPES = java.util.List.of("CYCLE", "FULL", "SPOT", "BLIND");

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "plan_number", nullable = false, updatable = false, length = 64)
    private String planNumber;

    @Column(name = "count_type", nullable = false, updatable = false, length = 64)
    private String countType;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "scheduled_at", nullable = false)
    private Instant scheduledAt;

    protected CountPlan() {
    }

    public CountPlan(String tenantId, String facilityRef, String planNumber, String countType, Instant scheduledAt) {
        super(tenantId);
        this.facilityRef = facilityRef;
        this.planNumber = planNumber;
        this.countType = countType;
        this.scheduledAt = scheduledAt;
        this.status = Status.PLANNED;
    }

    public String getFacilityRef() { return facilityRef; }
    public String getPlanNumber() { return planNumber; }
    public String getCountType() { return countType; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getScheduledAt() { return scheduledAt; }

    public boolean blind() {
        return "BLIND".equals(countType);
    }

    public interface Repository extends GovernedRepository<CountPlan> {
        Optional<CountPlan> findByTenantIdAndPlanNumber(String tenantId, String planNumber);

        @Query("""
                select p from CountPlan p where p.tenantId = :tenantId and (:status is null or p.status = :status)
                  and (:q is null or lower(p.planNumber) like :q or lower(p.facilityRef) like :q)
                order by p.id desc""")
        Page<CountPlan> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("q") String q, Pageable pageable);

        long countByTenantIdAndStatusIn(String tenantId, java.util.List<Status> statuses);
    }
}
