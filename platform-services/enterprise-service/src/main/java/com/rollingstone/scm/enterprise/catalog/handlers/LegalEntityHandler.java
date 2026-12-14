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
 * MDM-005 Legal entity: a registered company of the enterprise in one jurisdiction. The country is checked against
 * reference data and locked while ACTIVE; the enterprise can never change.
 */
@Component
public class LegalEntityHandler extends CodedHandler<LegalEntity, Requests.LegalEntityRequest> {

    private final LegalEntity.Repository repository;
    private final Enterprise.Repository enterprises;
    private final Organization.Repository organizations;
    private final ReferenceDataClient reference;

    public LegalEntityHandler(Lookups lookups, LegalEntity.Repository repository, Enterprise.Repository enterprises,
                              Organization.Repository organizations, ReferenceDataClient reference) {
        super(lookups);
        this.repository = repository;
        this.enterprises = enterprises;
        this.organizations = organizations;
        this.reference = reference;
    }

    @Override public MasterType type() { return MasterType.LEGAL_ENTITY; }
    @Override public Class<Requests.LegalEntityRequest> requestType() { return Requests.LegalEntityRequest.class; }
    @Override public LegalEntity.Repository repository() { return repository; }
    @Override protected LegalEntity newEntity(String tenantId, String code) { return new LegalEntity(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.ref("enterpriseCode", "Enterprise", MasterType.ENTERPRISE, "The group it belongs to").fixed(),
                FieldSpec.text("registeredName", "Registered name", true, "Exactly as in the commercial register"),
                FieldSpec.text("countryCode", "Country (jurisdiction)", true, "ISO 3166 alpha-2 (US); must be ACTIVE in reference data").locked(),
                FieldSpec.text("taxIdentifierRef", "Tax identifier reference", false, "Reference to the tax id held by the tax service, not the id itself"),
                FieldSpec.text("registrationNumber", "Registration number", false, null));
    }

    @Override
    protected void applyFields(LegalEntity e, Requests.LegalEntityRequest r) {
        Enterprise enterprise = lookups.require(enterprises, e.getTenantId(), r.enterpriseCode(), MasterType.ENTERPRISE, "enterpriseCode");
        if (!r.countryCode().equals(e.getCountryCode())) {
            reference.requireActive(e.getTenantId(), List.of(new Ref("COUNTRY", r.countryCode(), "countryCode")));
        }
        e.update(enterprise.getId(), r.registeredName().trim(), r.countryCode(), blankToNull(r.taxIdentifierRef()), blankToNull(r.registrationNumber()));
    }

    @Override
    protected void describe(LegalEntity e, Map<String, Object> v) {
        v.put("enterpriseCode", lookups.code(enterprises, e.getEnterpriseId()));
        v.put("registeredName", e.getRegisteredName());
        v.put("countryCode", e.getCountryCode());
        v.put("taxIdentifierRef", e.getTaxIdentifierRef());
        v.put("registrationNumber", e.getRegistrationNumber());
    }

    @Override
    public List<GovernedEntity> parents(LegalEntity e) {
        return List.of(enterprises.findById(e.getEnterpriseId()).orElseThrow());
    }

    @Override
    public long activeDependents(LegalEntity e) {
        return organizations.countByTenantIdAndLegalEntityIdAndLifecycleStatus(e.getTenantId(), e.getId(), Lifecycle.ACTIVE);
    }
}
