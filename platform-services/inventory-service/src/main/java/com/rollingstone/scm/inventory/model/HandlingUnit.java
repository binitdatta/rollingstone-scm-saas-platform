package com.rollingstone.scm.inventory.model;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * A physical container identified by a licence plate (LPN): pallet, case, tote. It belongs to one owner in one
 * facility, may sit inside another unit ({@code parentId}: cases on a pallet) and stands at a location. Balances on
 * the unit move with it. {@code sscc} is the GS1 serial shipping container code when the unit carries one.
 * Status: OPEN (can take stock), CLOSED (sealed), EMPTY (nothing left on it).
 */
@Entity
@Table(name = "handling_unit")
public class HandlingUnit extends GovernedEntity {

    public static final String OPEN = "OPEN";
    public static final String CLOSED = "CLOSED";
    public static final String EMPTY = "EMPTY";

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private Long ownerId;

    @Column(name = "lpn", nullable = false, updatable = false, length = 64)
    private String lpn;

    @Column(name = "hu_type", nullable = false, length = 64)
    private String huType;

    @Column(name = "parent_id")
    private Long parentId;

    @Column(name = "location_ref", length = 64)
    private String locationRef;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    @Column(name = "sscc", length = 18)
    private String sscc;

    protected HandlingUnit() {
    }

    public HandlingUnit(String tenantId, String facilityRef, Long ownerId, String lpn) {
        super(tenantId);
        this.facilityRef = facilityRef;
        this.ownerId = ownerId;
        this.lpn = lpn;
    }

    public String getFacilityRef() { return facilityRef; }
    public Long getOwnerId() { return ownerId; }
    public String getLpn() { return lpn; }
    public String getHuType() { return huType; }
    public void setHuType(String huType) { this.huType = huType; }
    public Long getParentId() { return parentId; }
    public void setParentId(Long parentId) { this.parentId = parentId; }
    public String getLocationRef() { return locationRef; }
    public void setLocationRef(String locationRef) { this.locationRef = locationRef; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getSscc() { return sscc; }
    public void setSscc(String sscc) { this.sscc = sscc; }

    public interface Repository extends GovernedRepository<HandlingUnit> {
        Optional<HandlingUnit> findByTenantIdAndFacilityRefAndLpn(String tenantId, String facilityRef, String lpn);
        Optional<HandlingUnit> findByTenantIdAndSscc(String tenantId, String sscc);
        List<HandlingUnit> findByTenantIdAndLpn(String tenantId, String lpn);
        List<HandlingUnit> findByTenantIdAndParentId(String tenantId, Long parentId);

        List<HandlingUnit> findByTenantIdAndFacilityRefAndLocationRef(String tenantId, String facilityRef, String locationRef);
        long countByTenantIdAndOwnerIdAndLifecycleStatus(String tenantId, Long ownerId, GovernedEntity.Lifecycle status);

        @org.springframework.data.jpa.repository.Query("select e from HandlingUnit e where e.tenantId = :tenantId"
                + " and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.lpn) like :q or lower(e.facilityRef) like :q or lower(e.locationRef) like :q)")
        org.springframework.data.domain.Page<HandlingUnit> search(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status,
                @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    }
}
