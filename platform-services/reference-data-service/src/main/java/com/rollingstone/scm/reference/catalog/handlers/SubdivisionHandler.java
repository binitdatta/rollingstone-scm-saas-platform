package com.rollingstone.scm.reference.catalog.handlers;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.rollingstone.scm.reference.catalog.CodedHandler;
import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.model.Country;
import com.rollingstone.scm.reference.model.GovernedEntity;
import com.rollingstone.scm.reference.model.Subdivision;

/** ISO 3166-2 subdivisions. The code must start with the country's alpha-2 code and a dash (US-CA, DE-BY). */
@Component
public class SubdivisionHandler extends CodedHandler<Subdivision, Requests.SubdivisionRequest> {

    private final Subdivision.Repository repository;
    private final Country.Repository countries;

    public SubdivisionHandler(Lookups lookups, Subdivision.Repository repository, Country.Repository countries) {
        super(lookups);
        this.repository = repository;
        this.countries = countries;
    }

    @Override
    public RefType type() {
        return RefType.SUBDIVISION;
    }

    @Override
    public Class<Requests.SubdivisionRequest> requestType() {
        return Requests.SubdivisionRequest.class;
    }

    @Override
    public Subdivision.Repository repository() {
        return repository;
    }

    @Override
    protected Subdivision newEntity(String tenantId, String code) {
        return new Subdivision(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(FieldSpec.ref("countryCode", "Country", RefType.COUNTRY, "Code of the country").locked());
    }

    @Override
    protected void applyFields(Subdivision e, Requests.SubdivisionRequest r) {
        Country country = lookups.require(countries, e.getTenantId(), r.countryCode(), RefType.COUNTRY, "countryCode");
        if (!e.getCode().startsWith(country.getIso2() + "-")) {
            throw new ApiException.BusinessRule("SUBDIVISION_CODE_FORMAT",
                    "A subdivision code starts with its country's ISO code and a dash, e.g. " + country.getIso2() + "-XX");
        }
        e.update(country.getId());
    }

    @Override
    protected void describe(Subdivision e, Map<String, Object> v) {
        v.put("countryCode", lookups.code(countries, e.getCountryId()));
    }

    @Override
    public List<GovernedEntity> parents(Subdivision e) {
        return List.of(countries.findById(e.getCountryId()).orElseThrow());
    }
}
