package com.rollingstone.scm.inventory.stock;

import java.time.Instant;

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

/** A frozen copy of every balance with stock in a facility at one instant (month end, audit, before a full count). */
@Entity
@Table(name = "inventory_snapshot")
public class InventorySnapshot extends GovernedEntity {

    public enum Status { COMPLETED }

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "snapshot_at", nullable = false, updatable = false)
    private Instant snapshotAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected InventorySnapshot() {
    }

    public InventorySnapshot(String tenantId, String facilityRef, Instant snapshotAt) {
        super(tenantId);
        this.facilityRef = facilityRef;
        this.snapshotAt = snapshotAt;
        this.status = Status.COMPLETED;
    }

    public String getFacilityRef() { return facilityRef; }
    public Instant getSnapshotAt() { return snapshotAt; }
    public Status getStatus() { return status; }

    public interface Repository extends GovernedRepository<InventorySnapshot> {
        @Query("select s from InventorySnapshot s where s.tenantId = :tenantId and (:facility is null or s.facilityRef = :facility) order by s.snapshotAt desc")
        Page<InventorySnapshot> search(@Param("tenantId") String tenantId, @Param("facility") String facility, Pageable pageable);

        boolean existsByTenantIdAndFacilityRefAndSnapshotAt(String tenantId, String facilityRef, Instant snapshotAt);
    }
}
