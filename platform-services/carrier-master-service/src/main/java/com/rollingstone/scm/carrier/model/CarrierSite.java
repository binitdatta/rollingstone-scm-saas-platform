package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A terminal, hub or office of a carrier: where it picks up and hands over, in its own time zone. */
@Entity
@Table(name = "carrier_site")
public class CarrierSite extends GovernedEntity {

    @Column(name = "carrier_id", nullable = false)
    private Long carrierId;

    @Column(name = "site_code", nullable = false)
    private String siteCode;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "facility_ref")
    private String facilityRef;

    @Column(name = "country_code", nullable = false, columnDefinition = "char(2)")
    private String countryCode;

    @Column(name = "postal_code")
    private String postalCode;

    @Column(name = "time_zone", nullable = false)
    private String timeZone;

    protected CarrierSite() {
    }

    public CarrierSite(String tenantId) {
        super(tenantId);
    }

    public Long getCarrierId() { return carrierId; }
    public void setCarrierId(Long carrierId) { this.carrierId = carrierId; }
    public String getSiteCode() { return siteCode; }
    public void setSiteCode(String siteCode) { this.siteCode = siteCode; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getFacilityRef() { return facilityRef; }
    public void setFacilityRef(String facilityRef) { this.facilityRef = facilityRef; }
    public String getCountryCode() { return countryCode; }
    public void setCountryCode(String countryCode) { this.countryCode = countryCode; }
    public String getPostalCode() { return postalCode; }
    public void setPostalCode(String postalCode) { this.postalCode = postalCode; }
    public String getTimeZone() { return timeZone; }
    public void setTimeZone(String timeZone) { this.timeZone = timeZone; }

    public interface Repository extends GovernedRepository<CarrierSite> {
        java.util.List<CarrierSite> findByTenantIdAndCarrierId(String tenantId, Long carrierId);
        java.util.Optional<CarrierSite> findByTenantIdAndCarrierIdAndSiteCode(String tenantId, Long carrierId, String siteCode);
    }
}
