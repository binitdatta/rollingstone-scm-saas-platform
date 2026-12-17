package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * A place stock can be: a bin, a pallet position, a floor lane, a staging spot. Scanners identify it by its barcode
 * (unique in the tenant). The operational state (OPEN, BLOCKED, MAINTENANCE) changes day to day without a new
 * approval; the layout fields (type, rack, barcode) are locked while the location is ACTIVE.
 */
@Entity
@Table(name = "location")
public class Location extends GovernedEntity {

    public enum OperationalState { OPEN, BLOCKED, MAINTENANCE }

    @Column(name = "zone_id", nullable = false, updatable = false)
    private Long zoneId;

    @Column(name = "rack_id")
    private Long rackId;

    @Column(name = "location_type_id", nullable = false)
    private Long locationTypeId;

    @Column(name = "code", nullable = false, updatable = false, length = 100)
    private String code;

    @Column(name = "bay", length = 16)
    private String bay;

    @Column(name = "level_code", length = 16)
    private String levelCode;

    @Column(name = "position_code", length = 16)
    private String positionCode;

    @Column(name = "barcode", nullable = false, length = 128)
    private String barcode;

    @Column(name = "pick_sequence", nullable = false, columnDefinition = "int unsigned")
    private Integer pickSequence;

    @Enumerated(EnumType.STRING)
    @Column(name = "operational_state", nullable = false)
    private OperationalState operationalState;

    protected Location() {
    }

    public Location(String tenantId, Long zoneId, String code) {
        super(tenantId);
        this.zoneId = zoneId;
        this.code = code;
    }

    public void update(Long rackId, Long locationTypeId, String bay, String levelCode, String positionCode, String barcode,
                       Integer pickSequence, OperationalState operationalState) {
        this.rackId = rackId;
        this.locationTypeId = locationTypeId;
        this.bay = bay;
        this.levelCode = levelCode;
        this.positionCode = positionCode;
        this.barcode = barcode;
        this.pickSequence = pickSequence;
        this.operationalState = operationalState;
    }

    public Long getZoneId() { return zoneId; }
    public Long getRackId() { return rackId; }
    public Long getLocationTypeId() { return locationTypeId; }
    public String getCode() { return code; }
    public String getBay() { return bay; }
    public String getLevelCode() { return levelCode; }
    public String getPositionCode() { return positionCode; }
    public String getBarcode() { return barcode; }
    public Integer getPickSequence() { return pickSequence; }
    public OperationalState getOperationalState() { return operationalState; }

    public interface Repository extends GovernedRepository<Location> {
        java.util.Optional<Location> findByTenantIdAndZoneIdAndCode(String tenantId, Long zoneId, String code);
        java.util.Optional<Location> findByTenantIdAndBarcode(String tenantId, String barcode);
        java.util.List<Location> findByTenantIdAndZoneIdInOrderByPickSequenceAscCodeAsc(String tenantId, java.util.Collection<Long> zoneIds);
        long countByTenantIdAndZoneIdAndLifecycleStatus(String tenantId, Long zoneId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndRackIdAndLifecycleStatus(String tenantId, Long rackId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndLocationTypeIdAndLifecycleStatus(String tenantId, Long locationTypeId, GovernedEntity.Lifecycle status);

        /** Optional status filter and a case-insensitive "contains" search on code and barcode. */
        @org.springframework.data.jpa.repository.Query("select l from Location l where l.tenantId = :tenantId"
                + " and (:status is null or l.lifecycleStatus = :status)"
                + " and (:q is null or lower(l.code) like :q or lower(l.barcode) like :q)")
        org.springframework.data.domain.Page<Location> search(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status,
                @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    }
}
