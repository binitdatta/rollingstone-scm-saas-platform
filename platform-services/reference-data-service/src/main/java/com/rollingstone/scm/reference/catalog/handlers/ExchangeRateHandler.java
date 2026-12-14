package com.rollingstone.scm.reference.catalog.handlers;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.ReferenceHandler;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.model.Currency;
import com.rollingstone.scm.reference.model.GovernedEntity;
import com.rollingstone.scm.reference.model.ExchangeRate;

/**
 * Effective-dated exchange rates. A rate is a fact observed at a time from a source, so it is recorded ACTIVE (no
 * approval step) and never edited: a wrong rate is deactivated and the right one recorded, keeping both in history.
 * Conversions always use the latest ACTIVE rate whose effective time is not after the requested time.
 */
@Component
public class ExchangeRateHandler extends ReferenceHandler<ExchangeRate, Requests.ExchangeRateRequest> {

    private final ExchangeRate.Repository repository;
    private final Currency.Repository currencies;
    private final Lookups lookups;

    public ExchangeRateHandler(ExchangeRate.Repository repository, Currency.Repository currencies, Lookups lookups) {
        this.repository = repository;
        this.currencies = currencies;
        this.lookups = lookups;
    }

    @Override
    public RefType type() {
        return RefType.EXCHANGE_RATE;
    }

    @Override
    public Class<Requests.ExchangeRateRequest> requestType() {
        return Requests.ExchangeRateRequest.class;
    }

    @Override
    public ExchangeRate.Repository repository() {
        return repository;
    }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("baseCurrency", "Base currency", RefType.CURRENCY, "1 unit of this currency ...").fixed(),
                FieldSpec.ref("quoteCurrency", "Quote currency", RefType.CURRENCY, "... = rate units of this one").fixed(),
                FieldSpec.text("rateType", "Rate type", true, "SPOT, BUDGET, AVERAGE ...").fixed(),
                FieldSpec.of("effectiveAt", "Effective from (UTC)", "DATETIME", true, "e.g. 2026-12-14T00:00:00Z").fixed(),
                FieldSpec.decimal("rate", "Rate", true, "Up to 12 decimals").fixed(),
                FieldSpec.text("source", "Source", true, "Where the rate comes from, e.g. ECB reference rate").fixed());
    }

    @Override
    public GovernedEntity.Lifecycle initialStatus() {
        return GovernedEntity.Lifecycle.ACTIVE;
    }

    @Override
    public boolean updatable() {
        return false;
    }

    @Override
    public ExchangeRate create(String tenantId, Requests.ExchangeRateRequest r) {
        Currency base = lookups.require(currencies, tenantId, r.baseCurrency(), RefType.CURRENCY, "baseCurrency");
        Currency quote = lookups.require(currencies, tenantId, r.quoteCurrency(), RefType.CURRENCY, "quoteCurrency");
        if (base.getId().equals(quote.getId())) {
            throw new ApiException.BusinessRule("SAME_CURRENCY", "Base and quote currency must differ");
        }
        if (repository.existsByTenantIdAndBaseCurrencyIdAndQuoteCurrencyIdAndRateTypeAndEffectiveAt(tenantId, base.getId(),
                quote.getId(), r.rateType(), r.effectiveAt())) {
            throw new ApiException.Conflict("RATE_ALREADY_EXISTS", "A " + r.rateType() + " rate " + base.getCode() + "/"
                    + quote.getCode() + " effective " + r.effectiveAt() + " already exists");
        }
        return new ExchangeRate(tenantId, base.getId(), quote.getId(), r.rateType(), r.effectiveAt(), r.rate(), r.source().trim());
    }

    @Override
    public void apply(ExchangeRate e, Requests.ExchangeRateRequest r) {
        throw new ApiException.BusinessRule("RECORD_IMMUTABLE",
                "Exchange rates are never edited: deactivate the wrong rate and record the correct one");
    }

    @Override
    protected void describe(ExchangeRate e, Map<String, Object> v) {
        v.put("baseCurrency", lookups.code(currencies, e.getBaseCurrencyId()));
        v.put("quoteCurrency", lookups.code(currencies, e.getQuoteCurrencyId()));
        v.put("rateType", e.getRateType());
        v.put("effectiveAt", e.getEffectiveAt());
        v.put("rate", e.getRate() == null ? null : e.getRate().stripTrailingZeros().toPlainString());
        v.put("source", e.getSource());
    }

    @Override
    public List<GovernedEntity> parents(ExchangeRate e) {
        return List.of(currencies.findById(e.getBaseCurrencyId()).orElseThrow(), currencies.findById(e.getQuoteCurrencyId()).orElseThrow());
    }

    @Override
    public Optional<ExchangeRate> find(String tenantId, String key) {
        return UomConversionHandler.parseId(key).flatMap(id -> repository.findByTenantIdAndId(tenantId, id));
    }

    /** {@code q} = a currency code: rates where it is base or quote. */
    @Override
    public Page<ExchangeRate> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable) {
        Long currencyId = null;
        if (q != null && !q.isBlank()) {
            currencyId = currencies.findByTenantIdAndCode(tenantId, q.trim().toUpperCase(Locale.ROOT)).map(Currency::getId).orElse(-1L);
        }
        Pageable sorted = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(Sort.Order.desc("effectiveAt"), Sort.Order.desc("id")));
        return repository.search(tenantId, status, currencyId, sorted);
    }

    @Override
    public String key(ExchangeRate e) {
        return String.valueOf(e.getId());
    }

    @Override
    public String summary(ExchangeRate e) {
        return e.getRateType() + " 1 " + lookups.code(currencies, e.getBaseCurrencyId()) + " = " + e.getRate().stripTrailingZeros().toPlainString()
                + " " + lookups.code(currencies, e.getQuoteCurrencyId()) + " from " + e.getEffectiveAt();
    }
}
