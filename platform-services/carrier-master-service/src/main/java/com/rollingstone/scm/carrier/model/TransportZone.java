package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A group of postal codes in one country (by prefix) that freight is priced and routed between. Addressed by its code. */
@Entity
@Table(name = "transport_zone")
public class TransportZone extends GovernedEntity {

    @Column(name = "zone_code", nullable = false, updatable = false)
    private String zoneCode;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "country_code", nullable = false, columnDefinition = "char(2)")
    private String countryCode;

    protected TransportZone() {
    }

    public TransportZone(String tenantId, String code) {
        super(tenantId);
        this.zoneCode = code;
    }

    public String getZoneCode() { return zoneCode; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getCountryCode() { return countryCode; }
    public void setCountryCode(String countryCode) { this.countryCode = countryCode; }

    public interface Repository extends GovernedRepository<TransportZone> {
        java.util.Optional<TransportZone> findByTenantIdAndZoneCode(String tenantId, String zoneCode);
        boolean existsByTenantIdAndZoneCode(String tenantId, String zoneCode);
        java.util.List<TransportZone> findByTenantIdAndCountryCode(String tenantId, String countryCode);
        @org.springframework.data.jpa.repository.Query("select e from TransportZone e where e.tenantId = :tenantId"
                + " and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.zoneCode) like :q or lower(e.name) like :q)")
        org.springframework.data.domain.Page<TransportZone> search(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status,
                @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    }
}
