package com.rollingstone.scm.warehouseoutbound.wave;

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

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/** 
 * Outbound orders of one facility that go to picking together. PLANNED -> RELEASING -> RELEASED, or PLANNED -> CANCELLED.
 * RELEASING is seen only while the orders are released one by one, or after a crash in between: releasing again goes on.
 */
@Entity
@Table(name = "wave", catalog = "scm_wave_db")
public class Wave extends GovernedEntity {

    public enum Status { PLANNED, RELEASING, RELEASED, CANCELLED }

    @Column(name = "facility_ref", nullable = false, length = 64, updatable = false)
    private String facilityRef;

    @Column(name = "wave_number", nullable = false, length = 64, updatable = false)
    private String waveNumber;

    @Column(name = "wave_type", nullable = false, length = 64, updatable = false)
    private String waveType;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "priority", nullable = false, columnDefinition = "int unsigned", updatable = false)
    private Integer priority;

    @Column(name = "ship_cutoff_at", updatable = false)
    private Instant shipCutoffAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    protected Wave() {
    }

    public Wave(String tenantId, String facilityRef, String waveNumber, String waveType, Integer priority, Instant shipCutoffAt) {
        super(tenantId);
        this.facilityRef = facilityRef;
        this.waveNumber = waveNumber;
        this.waveType = waveType;
        this.priority = priority;
        this.shipCutoffAt = shipCutoffAt;
    }

    public String getFacilityRef() { return facilityRef; }
    public String getWaveNumber() { return waveNumber; }
    public String getWaveType() { return waveType; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Integer getPriority() { return priority; }
    public Instant getShipCutoffAt() { return shipCutoffAt; }
    public Instant getReleasedAt() { return releasedAt; }
    public void setReleasedAt(Instant releasedAt) { this.releasedAt = releasedAt; }
    public Instant getClosedAt() { return closedAt; }
    public void setClosedAt(Instant closedAt) { this.closedAt = closedAt; }

    public interface Repository extends GovernedRepository<Wave> {
        Optional<Wave> findByTenantIdAndWaveNumber(String tenantId, String waveNumber);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from Wave e where e.id = :id")
        Wave lockById(@Param("id") Long id);

        @Query("select e from Wave e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:facility is null or e.facilityRef = :facility) and (:q is null or lower(e.waveNumber) like :q)")
        Page<Wave> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("facility") String facility, @Param("q") String q, Pageable pageable);
    }
}
