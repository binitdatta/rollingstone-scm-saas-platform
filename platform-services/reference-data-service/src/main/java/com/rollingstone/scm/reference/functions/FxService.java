package com.rollingstone.scm.reference.functions;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.model.Currency;
import com.rollingstone.scm.reference.model.ExchangeRate;
import com.rollingstone.scm.reference.model.GovernedEntity;
import com.rollingstone.scm.reference.tenant.TenantContext;

/**
 * Converts money with the rate in force at a point in time (default: now). Order of preference:
 * DIRECT (from/to recorded), INVERSE (to/from recorded, 1/rate), TRIANGULATED through USD or EUR.
 * The result is rounded to the target currency's minor units with banker's rounding (HALF_EVEN), the usual
 * convention for money; the rate itself is kept at 34 significant digits.
 */
@Service
public class FxService {

    private static final List<String> PIVOTS = List.of("USD", "EUR");

    public record Leg(String base, String quote, String rate, Instant effectiveAt, boolean inverted, String source) {
    }

    public record Result(String from, String to, BigDecimal amount, BigDecimal converted, String rate, String method,
                         String rateType, Instant at, List<Leg> legs) {
    }

    private record Quote(BigDecimal rate, List<Leg> legs) {
    }

    private final TenantContext tenants;
    private final Currency.Repository currencies;
    private final ExchangeRate.Repository rates;
    private final Clock clock;

    public FxService(TenantContext tenants, Currency.Repository currencies, ExchangeRate.Repository rates, Clock clock) {
        this.tenants = tenants;
        this.currencies = currencies;
        this.rates = rates;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Result convert(String tenant, String fromCode, String toCode, BigDecimal amount, Instant at, String rateType) {
        TenantContext.Scope scope = tenants.read(tenant);
        if (amount == null) {
            throw new ApiException.BadRequest("AMOUNT_REQUIRED", "amount is required");
        }
        String type = rateType == null || rateType.isBlank() ? "SPOT" : rateType.trim().toUpperCase(Locale.ROOT);
        Instant when = at == null ? clock.instant() : at;
        Currency from = active(scope.tenantId(), fromCode, "from");
        Currency to = active(scope.tenantId(), toCode, "to");
        if (from.getId().equals(to.getId())) {
            return new Result(from.getCode(), to.getCode(), amount, amount.setScale(to.getMinorUnits(), RoundingMode.HALF_EVEN), "1",
                    "IDENTITY", type, when, List.of());
        }
        String method = "DIRECT";
        Optional<Quote> quote = single(scope.tenantId(), from, to, type, when);
        if (quote.isPresent() && quote.get().legs().get(0).inverted()) {
            method = "INVERSE";
        }
        if (quote.isEmpty()) {
            for (String pivotCode : PIVOTS) {
                Optional<Currency> pivot = currencies.findByTenantIdAndCode(scope.tenantId(), pivotCode).filter(Currency::isActive);
                if (pivot.isEmpty() || pivot.get().getId().equals(from.getId()) || pivot.get().getId().equals(to.getId())) {
                    continue;
                }
                Optional<Quote> first = single(scope.tenantId(), from, pivot.get(), type, when);
                Optional<Quote> second = single(scope.tenantId(), pivot.get(), to, type, when);
                if (first.isPresent() && second.isPresent()) {
                    List<Leg> legs = new ArrayList<>(first.get().legs());
                    legs.addAll(second.get().legs());
                    quote = Optional.of(new Quote(first.get().rate().multiply(second.get().rate(), MathContext.DECIMAL128), legs));
                    method = "TRIANGULATED via " + pivotCode;
                    break;
                }
            }
        }
        Quote q = quote.orElseThrow(() -> new ApiException.BusinessRule("NO_EXCHANGE_RATE", "No ACTIVE " + type + " rate converts "
                + from.getCode() + " to " + to.getCode() + " at " + when + " (directly, inversely or through USD/EUR)"));
        BigDecimal converted = amount.multiply(q.rate(), MathContext.DECIMAL128).setScale(to.getMinorUnits(), RoundingMode.HALF_EVEN);
        return new Result(from.getCode(), to.getCode(), amount, converted, q.rate().stripTrailingZeros().toPlainString(), method, type, when,
                q.legs());
    }

    private Optional<Quote> single(String tenantId, Currency from, Currency to, String type, Instant at) {
        Optional<ExchangeRate> direct = latest(tenantId, from, to, type, at);
        if (direct.isPresent()) {
            ExchangeRate r = direct.get();
            return Optional.of(new Quote(r.getRate(), List.of(new Leg(from.getCode(), to.getCode(), plain(r.getRate()), r.getEffectiveAt(),
                    false, r.getSource()))));
        }
        Optional<ExchangeRate> reverse = latest(tenantId, to, from, type, at);
        return reverse.map(r -> new Quote(BigDecimal.ONE.divide(r.getRate(), MathContext.DECIMAL128),
                List.of(new Leg(to.getCode(), from.getCode(), plain(r.getRate()), r.getEffectiveAt(), true, r.getSource()))));
    }

    private Optional<ExchangeRate> latest(String tenantId, Currency base, Currency quote, String type, Instant at) {
        return rates.findFirstByTenantIdAndBaseCurrencyIdAndQuoteCurrencyIdAndRateTypeAndLifecycleStatusAndEffectiveAtLessThanEqualOrderByEffectiveAtDesc(
                tenantId, base.getId(), quote.getId(), type, GovernedEntity.Lifecycle.ACTIVE, at);
    }

    private Currency active(String tenantId, String code, String param) {
        if (code == null || code.isBlank()) {
            throw new ApiException.BadRequest("CURRENCY_REQUIRED", param + " is required");
        }
        Currency c = currencies.findByTenantIdAndCode(tenantId, code.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_REFERENCE", param + ": no currency '" + code + "'"));
        if (!c.isActive()) {
            throw new ApiException.BusinessRule("REFERENCE_NOT_ACTIVE", param + ": currency " + c.getCode() + " is " + c.getLifecycleStatus());
        }
        return c;
    }

    private static String plain(BigDecimal d) {
        return d.stripTrailingZeros().toPlainString();
    }
}
