package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A postal code prefix that belongs to a zone (606 = Chicago, LS = Leeds). The longest matching prefix wins. */
@Entity
@Table(name = "transport_zone_member")
public class TransportZoneMember extends GovernedEntity {

    @Column(name = "zone_id", nullable = false)
    private Long zoneId;

    @Column(name = "postal_prefix", nullable = false)
    private String postalPrefix;

    protected TransportZoneMember() {
    }

    public TransportZoneMember(String tenantId) {
        super(tenantId);
    }

    public Long getZoneId() { return zoneId; }
    public void setZoneId(Long zoneId) { this.zoneId = zoneId; }
    public String getPostalPrefix() { return postalPrefix; }
    public void setPostalPrefix(String postalPrefix) { this.postalPrefix = postalPrefix; }

    public interface Repository extends GovernedRepository<TransportZoneMember> {
        java.util.List<TransportZoneMember> findByTenantIdAndZoneId(String tenantId, Long zoneId);
        java.util.List<TransportZoneMember> findByTenantIdAndPostalPrefix(String tenantId, String postalPrefix);
    }
}
