package com.rollingstone.scm.enterprise.catalog.handlers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.enterprise.catalog.CodedHandler;
import com.rollingstone.scm.enterprise.catalog.DetailHandler;
import com.rollingstone.scm.enterprise.catalog.FieldSpec;
import com.rollingstone.scm.enterprise.catalog.Lookups;
import com.rollingstone.scm.enterprise.catalog.MasterType;
import com.rollingstone.scm.enterprise.catalog.Requests;
import com.rollingstone.scm.enterprise.common.error.ApiException;
import com.rollingstone.scm.enterprise.model.*;
import com.rollingstone.scm.enterprise.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.enterprise.reference.ReferenceDataClient;
import com.rollingstone.scm.enterprise.reference.ReferenceDataClient.Ref;

/**
 * Physical, mailing or billing address of a facility (one of each). Country and subdivision are checked against
 * reference data; the subdivision must lie in the country (US-IL in US).
 */
@Component
public class FacilityAddressHandler extends DetailHandler<FacilityAddress, Requests.FacilityAddressRequest> {

    private final FacilityAddress.Repository repository;
    private final Facility.Repository facilities;
    private final ReferenceDataClient reference;

    public FacilityAddressHandler(Lookups lookups, FacilityAddress.Repository repository, Facility.Repository facilities, ReferenceDataClient reference) {
        super(lookups);
        this.repository = repository;
        this.facilities = facilities;
        this.reference = reference;
    }

    @Override public MasterType type() { return MasterType.FACILITY_ADDRESS; }
    @Override public Class<Requests.FacilityAddressRequest> requestType() { return Requests.FacilityAddressRequest.class; }
    @Override public FacilityAddress.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("facilityCode", "Facility", MasterType.FACILITY, null).fixed(),
                FieldSpec.options("addressType", "Address type", List.of("PHYSICAL", "MAILING", "BILLING"), "One of each per facility").fixed(),
                FieldSpec.text("line1", "Street and number", true, null),
                FieldSpec.text("line2", "Line 2", false, null),
                FieldSpec.text("city", "City", true, null),
                FieldSpec.text("postalCode", "Postal code", false, null),
                FieldSpec.text("subdivision", "State / province", false, "ISO 3166-2, e.g. US-IL"),
                FieldSpec.text("countryCode", "Country", true, "ISO 3166 alpha-2"));
    }

    @Override
    public FacilityAddress create(String tenantId, Requests.FacilityAddressRequest r) {
        Facility f = lookups.require(facilities, tenantId, r.facilityCode(), MasterType.FACILITY, "facilityCode");
        if (repository.findByTenantIdAndFacilityIdAndAddressType(tenantId, f.getId(), r.addressType()).isPresent()) {
            throw new ApiException.Conflict("ADDRESS_TYPE_EXISTS", "Facility " + f.getCode() + " already has a " + r.addressType()
                    + " address; edit that one (an archived one keeps its slot: the database allows one per type)");
        }
        FacilityAddress a = new FacilityAddress(tenantId);
        fill(a, f, r);
        return a;
    }

    @Override
    public void apply(FacilityAddress a, Requests.FacilityAddressRequest r) {
        fill(a, lookups.require(facilities, a.getTenantId(), r.facilityCode(), MasterType.FACILITY, "facilityCode"), r);
    }

    private void fill(FacilityAddress a, Facility f, Requests.FacilityAddressRequest r) {
        String sub = blankToNull(r.subdivision());
        if (sub != null && !sub.startsWith(r.countryCode() + "-")) {
            throw new ApiException.BusinessRule("SUBDIVISION_COUNTRY_MISMATCH", "subdivision " + sub + " is not in country " + r.countryCode());
        }
        List<Ref> check = new ArrayList<>();
        if (!r.countryCode().equals(a.getCountryCode())) {
            check.add(new Ref("COUNTRY", r.countryCode(), "countryCode"));
        }
        if (sub != null && !sub.equals(a.getSubdivision())) {
            check.add(new Ref("SUBDIVISION", sub, "subdivision"));
        }
        reference.requireActive(a.getTenantId(), check);
        a.update(f.getId(), r.addressType(), r.line1().trim(), blankToNull(r.line2()), r.city().trim(), sub, blankToNull(r.postalCode()), r.countryCode());
    }

    @Override
    protected void describe(FacilityAddress a, Map<String, Object> v) {
        v.put("facilityCode", lookups.code(facilities, a.getFacilityId()));
        v.put("addressType", a.getAddressType() == null ? null : a.getAddressType().name());
        v.put("line1", a.getLine1());
        v.put("line2", a.getLine2());
        v.put("city", a.getCity());
        v.put("postalCode", a.getPostalCode());
        v.put("subdivision", a.getSubdivision());
        v.put("countryCode", a.getCountryCode());
    }

    @Override
    public List<GovernedEntity> parents(FacilityAddress a) {
        return List.of(facilities.findById(a.getFacilityId()).orElseThrow());
    }

    @Override
    public String summary(FacilityAddress a) {
        return lookups.code(facilities, a.getFacilityId()) + " " + a.getAddressType() + ": " + a.getLine1() + ", " + a.getCity() + " " + a.getCountryCode();
    }
}
