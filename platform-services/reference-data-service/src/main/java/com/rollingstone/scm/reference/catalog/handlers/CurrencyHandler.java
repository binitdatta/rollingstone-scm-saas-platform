package com.rollingstone.scm.reference.catalog.handlers;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.rollingstone.scm.reference.catalog.CodedHandler;
import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.model.Currency;
import com.rollingstone.scm.reference.model.ExchangeRate;
import com.rollingstone.scm.reference.model.GovernedEntity;

/** ISO 4217 currencies. ISO code and minor units are locked once ACTIVE: every stored amount is rounded with them. */
@Component
public class CurrencyHandler extends CodedHandler<Currency, Requests.CurrencyRequest> {

    private final Currency.Repository repository;
    private final ExchangeRate.Repository rates;

    public CurrencyHandler(Lookups lookups, Currency.Repository repository, ExchangeRate.Repository rates) {
        super(lookups);
        this.repository = repository;
        this.rates = rates;
    }

    @Override
    public RefType type() {
        return RefType.CURRENCY;
    }

    @Override
    public Class<Requests.CurrencyRequest> requestType() {
        return Requests.CurrencyRequest.class;
    }

    @Override
    public Currency.Repository repository() {
        return repository;
    }

    @Override
    protected Currency newEntity(String tenantId, String code) {
        return new Currency(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.text("isoCode", "ISO 4217 code", true, "Three letters, e.g. EUR").locked(),
                FieldSpec.number("minorUnits", "Minor units (decimals)", true, "0-6; 2 for USD, 0 for JPY, 3 for BHD").locked());
    }

    @Override
    protected void applyFields(Currency e, Requests.CurrencyRequest r) {
        unique(repository.findByTenantIdAndIsoCode(e.getTenantId(), r.isoCode()), e, "isoCode", r.isoCode());
        e.update(r.isoCode(), r.minorUnits());
    }

    @Override
    protected void describe(Currency e, Map<String, Object> v) {
        v.put("isoCode", e.getIsoCode());
        v.put("minorUnits", e.getMinorUnits());
    }

    @Override
    public long activeDependents(Currency e) {
        return rates.countUsing(e.getTenantId(), e.getId(), GovernedEntity.Lifecycle.ACTIVE);
    }
}
