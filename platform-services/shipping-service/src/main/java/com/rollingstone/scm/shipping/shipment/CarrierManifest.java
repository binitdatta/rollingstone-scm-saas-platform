package com.rollingstone.scm.shipping.shipment;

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

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * What one carrier collects at one facility: the packages of every shipment put on it. At most one OPEN manifest per
 * facility and carrier (the database's open_manifest_key); closing it ships every shipment on it.
 */
@Entity
@Table(name = "carrier_manifest")
public class CarrierManifest extends GovernedEntity {

    public enum Status { OPEN, CLOSED }

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "carrier_ref", nullable = false, updatable = false, length = 64)
    private String carrierRef;

    @Column(name = "manifest_number", nullable = false, updatable = false, length = 100)
    private String manifestNumber;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "closed_at")
    private Instant closedAt;

    protected CarrierManifest() {
    }

    public CarrierManifest(String tenantId, String facilityRef, String carrierRef, String manifestNumber) {
        super(tenantId);
        this.facilityRef = facilityRef;
        this.carrierRef = carrierRef;
        this.manifestNumber = manifestNumber;
    }

    public String getFacilityRef() { return facilityRef; }
    public String getCarrierRef() { return carrierRef; }
    public String getManifestNumber() { return manifestNumber; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getClosedAt() { return closedAt; }
    public void setClosedAt(Instant closedAt) { this.closedAt = closedAt; }

    public interface Repository extends GovernedRepository<CarrierManifest> {
        Optional<CarrierManifest> findByTenantIdAndManifestNumber(String tenantId, String manifestNumber);

        /** Only the ids: a manifest read before it is locked is stale when somebody else adds a shipment in between. */
        @Query("select e.id from CarrierManifest e where e.tenantId = :tenantId and e.facilityRef = :facility and e.carrierRef = :carrier and e.status = com.rollingstone.scm.shipping.shipment.CarrierManifest.Status.OPEN")
        java.util.List<Long> openIds(@Param("tenantId") String tenantId, @Param("facility") String facility, @Param("carrier") String carrier);

        Optional<CarrierManifest> findByTenantIdAndId(String tenantId, Long id);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from CarrierManifest e where e.id = :id")
        CarrierManifest lockById(@Param("id") Long id);
        @Query("select e from CarrierManifest e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:carrier is null or e.carrierRef = :carrier) and (:q is null or lower(e.manifestNumber) like :q or lower(e.facilityRef) like :q)")
        Page<CarrierManifest> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("carrier") String carrier, @Param("q") String q, Pageable pageable);
    }
}
