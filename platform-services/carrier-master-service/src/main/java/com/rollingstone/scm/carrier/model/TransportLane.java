package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;

/** A direction freight moves in: from an origin zone to a destination zone, with its road distance. Addressed by its code. */
@Entity
@Table(name = "transport_lane")
public class TransportLane extends GovernedEntity {

    @Column(name = "lane_code", nullable = false, updatable = false)
    private String laneCode;

    @Column(name = "origin_zone_id", nullable = false)
    private Long originZoneId;

    @Column(name = "destination_zone_id", nullable = false)
    private Long destinationZoneId;

    @Column(name = "distance_km", precision = 20, scale = 6)
    private BigDecimal distanceKm;

    protected TransportLane() {
    }

    public TransportLane(String tenantId, String code) {
        super(tenantId);
        this.laneCode = code;
    }

    public String getLaneCode() { return laneCode; }
    public Long getOriginZoneId() { return originZoneId; }
    public void setOriginZoneId(Long originZoneId) { this.originZoneId = originZoneId; }
    public Long getDestinationZoneId() { return destinationZoneId; }
    public void setDestinationZoneId(Long destinationZoneId) { this.destinationZoneId = destinationZoneId; }
    public BigDecimal getDistanceKm() { return distanceKm; }
    public void setDistanceKm(BigDecimal distanceKm) { this.distanceKm = distanceKm; }

    public interface Repository extends GovernedRepository<TransportLane> {
        java.util.Optional<TransportLane> findByTenantIdAndLaneCode(String tenantId, String laneCode);
        boolean existsByTenantIdAndLaneCode(String tenantId, String laneCode);
        java.util.List<TransportLane> findByTenantIdAndOriginZoneIdAndDestinationZoneId(String tenantId, Long originZoneId, Long destinationZoneId);
        java.util.List<TransportLane> findByTenantIdAndOriginZoneId(String tenantId, Long originZoneId);
        java.util.List<TransportLane> findByTenantIdAndDestinationZoneId(String tenantId, Long destinationZoneId);
        @org.springframework.data.jpa.repository.Query("select e from TransportLane e where e.tenantId = :tenantId"
                + " and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.laneCode) like :q)")
        org.springframework.data.domain.Page<TransportLane> search(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status,
                @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    }
}
