package com.rollingstone.scm.item.model;

import java.time.LocalDate;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** The customs tariff code of an item in one importing country, for a validity period. */
@Entity
@Table(name = "item_trade_classification")
public class ItemTradeClassification extends GovernedEntity {

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "country_code", nullable = false, columnDefinition = "char(2)")
    private String countryCode;

    @Column(name = "tariff_code", nullable = false)
    private String tariffCode;

    @Column(name = "origin_country_code", columnDefinition = "char(2)")
    private String originCountryCode;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected ItemTradeClassification() {
    }

    public ItemTradeClassification(String tenantId) {
        super(tenantId);
    }

    public void update(Long itemId, String countryCode, String tariffCode, String originCountryCode, LocalDate validFrom, LocalDate validTo) {
        this.itemId = itemId;
        this.countryCode = countryCode;
        this.tariffCode = tariffCode;
        this.originCountryCode = originCountryCode;
        this.validFrom = validFrom;
        this.validTo = validTo;
    }

    public Long getItemId() { return itemId; }
    public String getCountryCode() { return countryCode; }
    public String getTariffCode() { return tariffCode; }
    public String getOriginCountryCode() { return originCountryCode; }
    public LocalDate getValidFrom() { return validFrom; }
    public LocalDate getValidTo() { return validTo; }

    public interface Repository extends GovernedRepository<ItemTradeClassification> {
        java.util.List<ItemTradeClassification> findByTenantIdAndItemId(String tenantId, Long itemId);
        java.util.List<ItemTradeClassification> findByTenantIdAndItemIdAndCountryCode(String tenantId, Long itemId, String countryCode);
        long countByTenantIdAndItemIdAndLifecycleStatus(String tenantId, Long itemId, GovernedEntity.Lifecycle status);
    }
}
