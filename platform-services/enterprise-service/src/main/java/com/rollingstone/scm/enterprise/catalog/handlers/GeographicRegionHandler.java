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
 * A sales or operations region; regions nest (NA > US > US-MIDWEST) and may name one country, which is checked
 * against reference data. A region inside a country cannot hold a sub-region of another country.
 */
@Component
public class GeographicRegionHandler extends CodedHandler<GeographicRegion, Requests.GeographicRegionRequest> {

    private final GeographicRegion.Repository repository;
    private final Facility.Repository facilities;
    private final ReferenceDataClient reference;

    public GeographicRegionHandler(Lookups lookups, GeographicRegion.Repository repository, Facility.Repository facilities,
                                   ReferenceDataClient reference) {
        super(lookups);
        this.repository = repository;
        this.facilities = facilities;
        this.reference = reference;
    }

    @Override public MasterType type() { return MasterType.GEOGRAPHIC_REGION; }
    @Override public Class<Requests.GeographicRegionRequest> requestType() { return Requests.GeographicRegionRequest.class; }
    @Override public GeographicRegion.Repository repository() { return repository; }
    @Override protected GeographicRegion newEntity(String tenantId, String code) { return new GeographicRegion(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.ref("parentCode", "Parent region", MasterType.GEOGRAPHIC_REGION, "Empty for a top-level region").optional(),
                FieldSpec.text("countryCode", "Country", false, "ISO 3166 alpha-2, when the region lies in one country"));
    }

    @Override
    protected void applyFields(GeographicRegion e, Requests.GeographicRegionRequest r) {
        String country = blankToNull(r.countryCode());
        Long parentId = null;
        if (r.parentCode() != null && !r.parentCode().isBlank()) {
            GeographicRegion parent = lookups.require(repository, e.getTenantId(), r.parentCode(), MasterType.GEOGRAPHIC_REGION, "parentCode");
            for (GeographicRegion p = parent; p != null; p = p.getParentId() == null ? null : repository.findById(p.getParentId()).orElse(null)) {
                if (p.getId().equals(e.getId()) || p.getCode().equals(e.getCode())) {
                    throw new ApiException.BusinessRule("HIERARCHY_CYCLE", "Region " + e.getCode() + " cannot be placed under "
                            + parent.getCode() + ": that would make it its own ancestor");
                }
            }
            if (parent.getCountryCode() != null && country != null && !parent.getCountryCode().equals(country)) {
                throw new ApiException.BusinessRule("REGION_COUNTRY_MISMATCH", "Parent region " + parent.getCode() + " lies in "
                        + parent.getCountryCode() + "; a sub-region cannot lie in " + country);
            }
            parentId = parent.getId();
        }
        if (country != null && !country.equals(e.getCountryCode())) {
            reference.requireActive(e.getTenantId(), List.of(new Ref("COUNTRY", country, "countryCode")));
        }
        e.update(parentId, country);
    }

    @Override
    protected void describe(GeographicRegion e, Map<String, Object> v) {
        v.put("parentCode", lookups.code(repository, e.getParentId()));
        v.put("countryCode", e.getCountryCode());
    }

    @Override
    public List<GovernedEntity> parents(GeographicRegion e) {
        return e.getParentId() == null ? List.of() : List.of(repository.findById(e.getParentId()).orElseThrow());
    }

    @Override
    public long activeDependents(GeographicRegion e) {
        return repository.countByTenantIdAndParentIdAndLifecycleStatus(e.getTenantId(), e.getId(), Lifecycle.ACTIVE)
                + facilities.countByTenantIdAndRegionIdAndLifecycleStatus(e.getTenantId(), e.getId(), Lifecycle.ACTIVE);
    }
}
