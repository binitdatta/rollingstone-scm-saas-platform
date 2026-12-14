package com.rollingstone.scm.reference.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Effective-dated rate: 1 unit of the base currency = rate units of the quote currency. Immutable once recorded. */
@Entity
@Table(name = "exchange_rate")
public class ExchangeRate extends GovernedEntity {

    @Column(name = "base_currency_id", nullable = false, updatable = false)
    private Long baseCurrencyId;

    @Column(name = "quote_currency_id", nullable = false, updatable = false)
    private Long quoteCurrencyId;

    @Column(name = "rate_type", nullable = false, updatable = false, length = 32)
    private String rateType;

    @Column(name = "effective_at", nullable = false, updatable = false)
    private Instant effectiveAt;

    @Column(name = "rate", nullable = false, updatable = false, precision = 24, scale = 12)
    private BigDecimal rate;

    @Column(name = "source", nullable = false, length = 100)
    private String source;

    protected ExchangeRate() {
    }

    public ExchangeRate(String tenantId, Long baseCurrencyId, Long quoteCurrencyId, String rateType, Instant effectiveAt, BigDecimal rate, String source) {
        super(tenantId);
        this.baseCurrencyId = baseCurrencyId;
        this.quoteCurrencyId = quoteCurrencyId;
        this.rateType = rateType;
        this.effectiveAt = effectiveAt;
        this.rate = rate;
        this.source = source;
    }

    public Long getBaseCurrencyId() { return baseCurrencyId; }
    public Long getQuoteCurrencyId() { return quoteCurrencyId; }
    public String getRateType() { return rateType; }
    public Instant getEffectiveAt() { return effectiveAt; }
    public BigDecimal getRate() { return rate; }
    public String getSource() { return source; }

    public interface Repository extends GovernedRepository<ExchangeRate> {
        /** The rate in force at {@code at}: the latest ACTIVE one whose effective time is not after it. */
        Optional<ExchangeRate> findFirstByTenantIdAndBaseCurrencyIdAndQuoteCurrencyIdAndRateTypeAndLifecycleStatusAndEffectiveAtLessThanEqualOrderByEffectiveAtDesc(
                String tenantId, Long baseCurrencyId, Long quoteCurrencyId, String rateType, GovernedEntity.Lifecycle status, Instant at);

        boolean existsByTenantIdAndBaseCurrencyIdAndQuoteCurrencyIdAndRateTypeAndEffectiveAt(String tenantId, Long baseCurrencyId,
                Long quoteCurrencyId, String rateType, Instant effectiveAt);

        @org.springframework.data.jpa.repository.Query("select count(r) from ExchangeRate r where r.tenantId = :tenantId"
                + " and (r.baseCurrencyId = :currencyId or r.quoteCurrencyId = :currencyId) and r.lifecycleStatus = :status")
        long countUsing(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                        @org.springframework.data.repository.query.Param("currencyId") Long currencyId,
                        @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status);

        @org.springframework.data.jpa.repository.Query("select r from ExchangeRate r where r.tenantId = :tenantId"
                + " and (:status is null or r.lifecycleStatus = :status)"
                + " and (:currencyId is null or r.baseCurrencyId = :currencyId or r.quoteCurrencyId = :currencyId)")
        org.springframework.data.domain.Page<ExchangeRate> search(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status,
                @org.springframework.data.repository.query.Param("currencyId") Long currencyId,
                org.springframework.data.domain.Pageable pageable);
    }
}
