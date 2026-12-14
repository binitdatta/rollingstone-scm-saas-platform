package com.rollingstone.scm.reference.catalog.handlers;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.rollingstone.scm.reference.catalog.CodedHandler;
import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.model.Country;
import com.rollingstone.scm.reference.model.GovernedEntity;
import com.rollingstone.scm.reference.model.Subdivision;
import com.rollingstone.scm.reference.model.TaxClassification;

/** Countries (ISO 3166-1). ISO codes are locked once ACTIVE: addresses and tax rules elsewhere rely on them. */
@Component
public class CountryHandler extends CodedHandler<Country, Requests.CountryRequest> {

    private final Country.Repository repository;
    private final Subdivision.Repository subdivisions;
    private final TaxClassification.Repository taxClassifications;

    public CountryHandler(Lookups lookups, Country.Repository repository, Subdivision.Repository subdivisions, TaxClassification.Repository taxClassifications) {
        super(lookups);
        this.repository = repository;
        this.subdivisions = subdivisions;
        this.taxClassifications = taxClassifications;
    }

    @Override
    public RefType type() {
        return RefType.COUNTRY;
    }

    @Override
    public Class<Requests.CountryRequest> requestType() {
        return Requests.CountryRequest.class;
    }

    @Override
    public Country.Repository repository() {
        return repository;
    }

    @Override
    protected Country newEntity(String tenantId, String code) {
        return new Country(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.text("iso2", "ISO alpha-2", true, "Two letters, e.g. US").locked(),
                FieldSpec.text("iso3", "ISO alpha-3", true, "Three letters, e.g. USA").locked());
    }

    @Override
    protected void applyFields(Country e, Requests.CountryRequest r) {
        unique(repository.findByTenantIdAndIso2(e.getTenantId(), r.iso2()), e, "iso2", r.iso2());
        unique(repository.findByTenantIdAndIso3(e.getTenantId(), r.iso3()), e, "iso3", r.iso3());
        e.update(r.iso2(), r.iso3());
    }

    @Override
    protected void describe(Country e, Map<String, Object> v) {
        v.put("iso2", e.getIso2());
        v.put("iso3", e.getIso3());
    }

    @Override
    public long activeDependents(Country e) {
        return subdivisions.countByTenantIdAndCountryIdAndLifecycleStatus(e.getTenantId(), e.getId(), GovernedEntity.Lifecycle.ACTIVE)
                + taxClassifications.countByTenantIdAndCountryIdAndLifecycleStatus(e.getTenantId(), e.getId(), GovernedEntity.Lifecycle.ACTIVE);
    }
}
