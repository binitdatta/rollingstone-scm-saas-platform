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

import com.rollingstone.scm.enterprise.common.json.JsonSupport;

/**
 * A capability of a facility, with an optional JSON object of settings ({"minTempC": 2, "maxTempC": 8}). Each
 * capability once per facility; turning it off (enabled=false) keeps the record and its settings.
 */
@Component
public class FacilityCapabilityHandler extends DetailHandler<FacilityCapability, Requests.FacilityCapabilityRequest> {

    private final FacilityCapability.Repository repository;
    private final Facility.Repository facilities;
    private final Capability.Repository capabilities;
    private final JsonSupport json;

    public FacilityCapabilityHandler(Lookups lookups, FacilityCapability.Repository repository, Facility.Repository facilities,
                                     Capability.Repository capabilities, JsonSupport json) {
        super(lookups);
        this.repository = repository;
        this.facilities = facilities;
        this.capabilities = capabilities;
        this.json = json;
    }

    @Override public MasterType type() { return MasterType.FACILITY_CAPABILITY; }
    @Override public Class<Requests.FacilityCapabilityRequest> requestType() { return Requests.FacilityCapabilityRequest.class; }
    @Override public FacilityCapability.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("facilityCode", "Facility", MasterType.FACILITY, null).fixed(),
                FieldSpec.ref("capabilityCode", "Capability", MasterType.CAPABILITY, null).fixed(),
                FieldSpec.bool("enabled", "Enabled", "Untick to switch it off temporarily"),
                FieldSpec.json("configuration", "Settings (JSON object)", "e.g. {\"minTempC\": 2, \"maxTempC\": 8}"));
    }

    @Override
    public FacilityCapability create(String tenantId, Requests.FacilityCapabilityRequest r) {
        Facility f = lookups.require(facilities, tenantId, r.facilityCode(), MasterType.FACILITY, "facilityCode");
        Capability c = lookups.require(capabilities, tenantId, r.capabilityCode(), MasterType.CAPABILITY, "capabilityCode");
        if (repository.findByTenantIdAndFacilityIdAndCapabilityId(tenantId, f.getId(), c.getId()).isPresent()) {
            throw new ApiException.Conflict("CAPABILITY_ALREADY_ASSIGNED", "Facility " + f.getCode() + " already has " + c.getCode());
        }
        FacilityCapability fc = new FacilityCapability(tenantId);
        fill(fc, f, c, r);
        return fc;
    }

    @Override
    public void apply(FacilityCapability fc, Requests.FacilityCapabilityRequest r) {
        String t = fc.getTenantId();
        fill(fc, lookups.require(facilities, t, r.facilityCode(), MasterType.FACILITY, "facilityCode"),
                lookups.require(capabilities, t, r.capabilityCode(), MasterType.CAPABILITY, "capabilityCode"), r);
    }

    private void fill(FacilityCapability fc, Facility f, Capability c, Requests.FacilityCapabilityRequest r) {
        tools.jackson.databind.JsonNode cfg = r.configuration();
        if (cfg != null && !cfg.isNull() && !cfg.isObject()) {
            throw new ApiException.BusinessRule("CONFIGURATION_NOT_OBJECT", "configuration must be a JSON object such as {\"minTempC\": 2}");
        }
        fc.update(f.getId(), c.getId(), r.enabled() == null || r.enabled(), cfg == null || cfg.isNull() || cfg.isEmpty() ? null : json.write(cfg));
    }

    @Override
    protected void describe(FacilityCapability fc, Map<String, Object> v) {
        v.put("facilityCode", lookups.code(facilities, fc.getFacilityId()));
        v.put("capabilityCode", lookups.code(capabilities, fc.getCapabilityId()));
        v.put("enabled", fc.getEnabled());
        v.put("configuration", fc.getConfiguration() == null ? null : json.read(fc.getConfiguration()));
    }

    @Override
    public List<GovernedEntity> parents(FacilityCapability fc) {
        return List.of(facilities.findById(fc.getFacilityId()).orElseThrow(), capabilities.findById(fc.getCapabilityId()).orElseThrow());
    }

    @Override
    public String summary(FacilityCapability fc) {
        return lookups.code(facilities, fc.getFacilityId()) + " " + lookups.code(capabilities, fc.getCapabilityId())
                + (Boolean.FALSE.equals(fc.getEnabled()) ? " (off)" : "");
    }
}
