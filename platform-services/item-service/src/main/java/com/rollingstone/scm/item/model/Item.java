package com.rollingstone.scm.item.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A stock keeping unit (SKU): what is stored, picked, counted and shipped. */
@Entity
@Table(name = "item")
public class Item extends CodedEntity {

    public enum Rotation { FIFO, FEFO, LIFO }

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "base_uom_ref", nullable = false)
    private String baseUomRef;

    @Column(name = "handling_profile_id")
    private Long handlingProfileId;

    @Column(name = "temperature_profile_id")
    private Long temperatureProfileId;

    @Column(name = "hazmat_profile_id")
    private Long hazmatProfileId;

    @Column(name = "lot_controlled", nullable = false)
    private Boolean lotControlled;

    @Column(name = "serial_controlled", nullable = false)
    private Boolean serialControlled;

    @Column(name = "catch_weight", nullable = false)
    private Boolean catchWeight;

    @Column(name = "shelf_life_days", columnDefinition = "int unsigned")
    private Integer shelfLifeDays;

    @Column(name = "min_remaining_days", columnDefinition = "int unsigned")
    private Integer minRemainingDays;

    @Enumerated(EnumType.STRING)
    @Column(name = "rotation_method", nullable = false)
    private Rotation rotationMethod;

    protected Item() {
    }

    public Item(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long productId, String baseUomRef, Long handlingProfileId, Long temperatureProfileId, Long hazmatProfileId, Boolean lotControlled, Boolean serialControlled, Boolean catchWeight, Integer shelfLifeDays, Integer minRemainingDays, Rotation rotationMethod) {
        this.productId = productId;
        this.baseUomRef = baseUomRef;
        this.handlingProfileId = handlingProfileId;
        this.temperatureProfileId = temperatureProfileId;
        this.hazmatProfileId = hazmatProfileId;
        this.lotControlled = lotControlled;
        this.serialControlled = serialControlled;
        this.catchWeight = catchWeight;
        this.shelfLifeDays = shelfLifeDays;
        this.minRemainingDays = minRemainingDays;
        this.rotationMethod = rotationMethod;
    }

    public Long getProductId() { return productId; }
    public String getBaseUomRef() { return baseUomRef; }
    public Long getHandlingProfileId() { return handlingProfileId; }
    public Long getTemperatureProfileId() { return temperatureProfileId; }
    public Long getHazmatProfileId() { return hazmatProfileId; }
    public Boolean getLotControlled() { return lotControlled; }
    public Boolean getSerialControlled() { return serialControlled; }
    public Boolean getCatchWeight() { return catchWeight; }
    public Integer getShelfLifeDays() { return shelfLifeDays; }
    public Integer getMinRemainingDays() { return minRemainingDays; }
    public Rotation getRotationMethod() { return rotationMethod; }

    public interface Repository extends CodedRepository<Item> {
        long countByTenantIdAndProductIdAndLifecycleStatus(String tenantId, Long productId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndHandlingProfileIdAndLifecycleStatus(String tenantId, Long id, GovernedEntity.Lifecycle status);
        long countByTenantIdAndTemperatureProfileIdAndLifecycleStatus(String tenantId, Long id, GovernedEntity.Lifecycle status);
        long countByTenantIdAndHazmatProfileIdAndLifecycleStatus(String tenantId, Long id, GovernedEntity.Lifecycle status);
        java.util.List<Item> findByTenantIdAndProductId(String tenantId, Long productId);
        java.util.List<Item> findByTenantIdAndIdIn(String tenantId, java.util.Collection<Long> ids);
    }
}
