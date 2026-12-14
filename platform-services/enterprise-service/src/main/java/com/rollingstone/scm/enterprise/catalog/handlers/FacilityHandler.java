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
 * A physical site. Its code is what warehouse, inventory, transport and order services store as facility_ref, so it
 * can never change; the organization that runs it and its type are locked while ACTIVE. The time zone must be an IANA
 * region id (America/Chicago): opening hours and cut-off times are local to the site.
 */
@Component
public class FacilityHandler extends CodedHandler<Facility, Requests.FacilityRequest> {

    private final Facility.Repository repository;
    private final Organization.Repository organizations;
    private final FacilityType.Repository types;
    private final GeographicRegion.Repository regions;
    private final FacilityRelationship.Repository relationships;
    private final NetworkFacility.Repository memberships;
    private final OrganizationFacility.Repository responsibilities;

    public FacilityHandler(Lookups lookups, Facility.Repository repository, Organization.Repository organizations, FacilityType.Repository types,
                           GeographicRegion.Repository regions, FacilityRelationship.Repository relationships,
                           NetworkFacility.Repository memberships, OrganizationFacility.Repository responsibilities) {
        super(lookups);
        this.repository = repository;
        this.organizations = organizations;
        this.types = types;
        this.regions = regions;
        this.relationships = relationships;
        this.memberships = memberships;
        this.responsibilities = responsibilities;
    }

    @Override public MasterType type() { return MasterType.FACILITY; }
    @Override public Class<Requests.FacilityRequest> requestType() { return Requests.FacilityRequest.class; }
    @Override public Facility.Repository repository() { return repository; }
    @Override protected Facility newEntity(String tenantId, String code) { return new Facility(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.ref("organizationCode", "Operating organization", MasterType.ORGANIZATION, null).locked(),
                FieldSpec.ref("facilityTypeCode", "Facility type", MasterType.FACILITY_TYPE, "DC, STORE, PLANT ...").locked(),
                FieldSpec.ref("regionCode", "Region", MasterType.GEOGRAPHIC_REGION, null).optional(),
                FieldSpec.text("timeZone", "Time zone", true, "IANA id, e.g. America/Chicago"),
                FieldSpec.decimal("latitude", "Latitude", false, "-90 .. 90, up to 6 decimals"),
                FieldSpec.decimal("longitude", "Longitude", false, "-180 .. 180, up to 6 decimals"));
    }

    @Override
    protected void applyFields(Facility e, Requests.FacilityRequest r) {
        String t = e.getTenantId();
        Organization org = lookups.require(organizations, t, r.organizationCode(), MasterType.ORGANIZATION, "organizationCode");
        FacilityType type = lookups.require(types, t, r.facilityTypeCode(), MasterType.FACILITY_TYPE, "facilityTypeCode");
        Long regionId = r.regionCode() == null || r.regionCode().isBlank() ? null
                : lookups.require(regions, t, r.regionCode(), MasterType.GEOGRAPHIC_REGION, "regionCode").getId();
        String zone = timeZone(r.timeZone());
        if ((r.latitude() == null) != (r.longitude() == null)) {
            throw new ApiException.BusinessRule("COORDINATES_INCOMPLETE", "Give both latitude and longitude, or neither");
        }
        e.update(org.getId(), type.getId(), regionId, zone, r.latitude(), r.longitude());
    }

    /** A region-based IANA id (or UTC); fixed offsets such as +02:00 are refused, they ignore daylight saving time. */
    public static String timeZone(String raw) {
        String zone = raw == null ? "" : raw.trim();
        try {
            java.time.ZoneId id = java.time.ZoneId.of(zone);
            if (id instanceof java.time.ZoneOffset || !(zone.contains("/") || zone.equals("UTC"))) {
                throw new java.time.DateTimeException("not a region id");
            }
            return id.getId();
        } catch (java.time.DateTimeException ex) {
            throw new ApiException.BusinessRule("INVALID_TIME_ZONE", "timeZone '" + raw + "' is not an IANA time zone such as America/Chicago");
        }
    }

    @Override
    protected void describe(Facility e, Map<String, Object> v) {
        v.put("organizationCode", lookups.code(organizations, e.getOrganizationId()));
        v.put("facilityTypeCode", lookups.code(types, e.getFacilityTypeId()));
        v.put("regionCode", lookups.code(regions, e.getRegionId()));
        v.put("timeZone", e.getTimeZone());
        v.put("latitude", e.getLatitude());
        v.put("longitude", e.getLongitude());
    }

    @Override
    public List<GovernedEntity> parents(Facility e) {
        List<GovernedEntity> p = new ArrayList<>();
        p.add(organizations.findById(e.getOrganizationId()).orElseThrow());
        p.add(types.findById(e.getFacilityTypeId()).orElseThrow());
        if (e.getRegionId() != null) {
            p.add(regions.findById(e.getRegionId()).orElseThrow());
        }
        return p;
    }

    /** Links to other records block deactivation; its own details (addresses, hours ...) do not. */
    @Override
    public long activeDependents(Facility e) {
        String t = e.getTenantId();
        return relationships.countByTenantIdAndSourceFacilityIdAndLifecycleStatus(t, e.getId(), Lifecycle.ACTIVE)
                + relationships.countByTenantIdAndTargetFacilityIdAndLifecycleStatus(t, e.getId(), Lifecycle.ACTIVE)
                + memberships.countByTenantIdAndFacilityIdAndLifecycleStatus(t, e.getId(), Lifecycle.ACTIVE)
                + responsibilities.countByTenantIdAndFacilityIdAndLifecycleStatus(t, e.getId(), Lifecycle.ACTIVE);
    }
}
