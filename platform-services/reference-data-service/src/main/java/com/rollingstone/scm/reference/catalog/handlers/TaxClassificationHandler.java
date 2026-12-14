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
import com.rollingstone.scm.reference.model.TaxClassification;

/** Tax treatments per country. The country is locked once ACTIVE. */
@Component
public class TaxClassificationHandler extends CodedHandler<TaxClassification, Requests.TaxClassificationRequest> {

    private final TaxClassification.Repository repository;
    private final Country.Repository countries;

    public TaxClassificationHandler(Lookups lookups, TaxClassification.Repository repository, Country.Repository countries) {
        super(lookups);
        this.repository = repository;
        this.countries = countries;
    }

    @Override
    public RefType type() {
        return RefType.TAX_CLASSIFICATION;
    }

    @Override
    public Class<Requests.TaxClassificationRequest> requestType() {
        return Requests.TaxClassificationRequest.class;
    }

    @Override
    public TaxClassification.Repository repository() {
        return repository;
    }

    @Override
    protected TaxClassification newEntity(String tenantId, String code) {
        return new TaxClassification(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(FieldSpec.ref("countryCode", "Country", RefType.COUNTRY, "Country whose tax law this classification belongs to").locked());
    }

    @Override
    protected void applyFields(TaxClassification e, Requests.TaxClassificationRequest r) {
        e.update(lookups.require(countries, e.getTenantId(), r.countryCode(), RefType.COUNTRY, "countryCode").getId());
    }

    @Override
    protected void describe(TaxClassification e, Map<String, Object> v) {
        v.put("countryCode", lookups.code(countries, e.getCountryId()));
    }

    @Override
    public List<GovernedEntity> parents(TaxClassification e) {
        return List.of(countries.findById(e.getCountryId()).orElseThrow());
    }
}
