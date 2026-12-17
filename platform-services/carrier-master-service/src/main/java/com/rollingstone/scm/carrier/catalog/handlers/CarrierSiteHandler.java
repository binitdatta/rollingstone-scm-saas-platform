package com.rollingstone.scm.carrier.catalog.handlers;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.DetailHandler;
import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.Lookups;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierSite;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.remote.OwnerServices;
import com.rollingstone.scm.carrier.remote.OwnerServices.Ref;

/**
 * A terminal, hub or office of a carrier, in its own IANA time zone (pick-up times are local). It may name the
 * tenant's facility it serves (checked with enterprise-service), e.g. the terminal that collects from DC-CHI.
 */
@Component
public class CarrierSiteHandler extends DetailHandler<CarrierSite, Requests.CarrierSiteRequest> {

    private final CarrierSite.Repository repository;
    private final CarrierRefs refs;
    private final OwnerServices owners;

    public CarrierSiteHandler(Lookups lookups, CarrierSite.Repository repository, CarrierRefs refs, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.CARRIER_SITE; }
    @Override public Class<Requests.CarrierSiteRequest> requestType() { return Requests.CarrierSiteRequest.class; }
    @Override public CarrierSite.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.text("siteCode", "Site code", true, "e.g. CHI-TERMINAL").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.text("facilityCode", "Our facility it serves", false, "Facility code in enterprise-service, e.g. DC-CHI"),
                FieldSpec.text("countryCode", "Country", true, "ISO 3166 alpha-2"),
                FieldSpec.text("postalCode", "Postal code", false, null),
                FieldSpec.text("timeZone", "Time zone", true, "IANA, e.g. America/Chicago"));
    }

    @Override
    public CarrierSite create(String tenantId, Requests.CarrierSiteRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        String code = r.siteCode().trim().toUpperCase(Locale.ROOT);
        repository.findByTenantIdAndCarrierIdAndSiteCode(tenantId, carrier.getId(), code).ifPresent(o -> {
            throw new ApiException.Conflict("SITE_CODE_EXISTS", "Carrier " + carrier.getCarrierCode() + " already has a site " + code + " (#" + o.getId() + ")");
        });
        CarrierSite s = new CarrierSite(tenantId);
        s.setCarrierId(carrier.getId());
        s.setSiteCode(code);
        fill(s, r);
        return s;
    }

    @Override
    public void apply(CarrierSite s, Requests.CarrierSiteRequest r) {
        fill(s, r);
    }

    private void fill(CarrierSite s, Requests.CarrierSiteRequest r) {
        String facility = Rules.upper(r.facilityCode());
        Rules.timeZone(r.timeZone());
        List<Ref> check = new ArrayList<>();
        if (!r.countryCode().equals(s.getCountryCode())) {
            check.add(Ref.country(r.countryCode(), "countryCode"));
        }
        if (facility != null && !Objects.equals(facility, s.getFacilityRef())) {
            check.add(Ref.facility(facility, "facilityCode"));
        }
        owners.requireActive(s.getTenantId(), check);
        s.setName(r.name().trim());
        s.setFacilityRef(facility);
        s.setCountryCode(r.countryCode());
        s.setPostalCode(blankToNull(r.postalCode()));
        s.setTimeZone(r.timeZone().trim());
    }

    @Override
    protected void describe(CarrierSite s, Map<String, Object> v) {
        v.put("carrierCode", refs.carrierCode(s.getCarrierId()));
        v.put("siteCode", s.getSiteCode());
        v.put("name", s.getName());
        v.put("facilityCode", s.getFacilityRef());
        v.put("countryCode", s.getCountryCode());
        v.put("postalCode", s.getPostalCode());
        v.put("timeZone", s.getTimeZone());
    }

    @Override
    public List<GovernedEntity> parents(CarrierSite s) {
        return List.of(refs.carrierById(s.getCarrierId()));
    }

    @Override
    public String summary(CarrierSite s) {
        return refs.carrierCode(s.getCarrierId()) + "/" + s.getSiteCode() + " - " + s.getName();
    }
}
