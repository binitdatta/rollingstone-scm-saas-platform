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
 * A comparison of this service's on-hand totals per owner and item in a facility with another system's (an ERP, a
 * 3PL's WMS). COMPLETED when every line matched, MISMATCHED otherwise. Nothing is adjusted automatically.
 */
@Entity
@Table(name = "inventory_reconciliation")
public class InventoryReconciliation extends GovernedEntity {

    public enum Status { COMPLETED, MISMATCHED }

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "source_system", nullable = false, updatable = false, length = 64)
    private String sourceSystem;

    @Column(name = "run_number", nullable = false, updatable = false, length = 64)
    private String runNumber;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    protected InventoryReconciliation() {
    }

    public InventoryReconciliation(String tenantId, String facilityRef, String sourceSystem, String runNumber, Instant startedAt) {
        super(tenantId);
        this.facilityRef = facilityRef;
        this.sourceSystem = sourceSystem;
        this.runNumber = runNumber;
        this.startedAt = startedAt;
        this.status = Status.COMPLETED;
    }

    public String getFacilityRef() { return facilityRef; }
    public String getSourceSystem() { return sourceSystem; }
    public String getRunNumber() { return runNumber; }
    public Status getStatus() { return status; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getFinishedAt() { return finishedAt; }

    public void finish(Status status, Instant at) {
        this.status = status;
        this.finishedAt = at;
    }

    public interface Repository extends GovernedRepository<InventoryReconciliation> {
        Optional<InventoryReconciliation> findByTenantIdAndRunNumber(String tenantId, String runNumber);

        @Query("select r from InventoryReconciliation r where r.tenantId = :tenantId and (:status is null or r.status = :status) order by r.id desc")
        Page<InventoryReconciliation> search(@Param("tenantId") String tenantId, @Param("status") Status status, Pageable pageable);
    }
}
