package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** Physical, mailing or billing address of a facility (at most one of each). */
@Entity
@Table(name = "facility_address")
public class FacilityAddress extends GovernedEntity {

    public enum Type { PHYSICAL, MAILING, BILLING }


    @Column(name = "facility_id", nullable = false)
    private Long facilityId;

    @Enumerated(EnumType.STRING)
    @Column(name = "address_type", nullable = false)
    private Type addressType;

    @Column(name = "line1", nullable = false)
    private String line1;

    @Column(name = "line2")
    private String line2;

    @Column(name = "city", nullable = false, length = 100)
    private String city;

    @Column(name = "subdivision", length = 100)
    private String subdivision;

    @Column(name = "postal_code", length = 32)
    private String postalCode;

    @Column(name = "country_code", nullable = false, columnDefinition = "char(2)")
    private String countryCode;

    protected FacilityAddress() {
    }

    public FacilityAddress(String tenantId) {
        super(tenantId);
    }

    public void update(Long facilityId, Type addressType, String line1, String line2, String city, String subdivision, String postalCode, String countryCode) {
        this.facilityId = facilityId;
        this.addressType = addressType;
        this.line1 = line1;
        this.line2 = line2;
        this.city = city;
        this.subdivision = subdivision;
        this.postalCode = postalCode;
        this.countryCode = countryCode;
    }

    public Long getFacilityId() { return facilityId; }
    public Type getAddressType() { return addressType; }
    public String getLine1() { return line1; }
    public String getLine2() { return line2; }
    public String getCity() { return city; }
    public String getSubdivision() { return subdivision; }
    public String getPostalCode() { return postalCode; }
    public String getCountryCode() { return countryCode; }

    public interface Repository extends GovernedRepository<FacilityAddress> {
        java.util.Optional<FacilityAddress> findByTenantIdAndFacilityIdAndAddressType(String tenantId, Long facilityId, Type addressType);
        java.util.List<FacilityAddress> findByTenantIdAndFacilityId(String tenantId, Long facilityId);

    }
}
