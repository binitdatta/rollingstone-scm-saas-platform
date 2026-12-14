package com.rollingstone.scm.item.model;

import java.math.BigDecimal;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A packaging level of an item (EACH, INNER, CASE, PALLET) with its quantity in base units, size and weight. */
@Entity
@Table(name = "item_packaging")
public class ItemPackaging extends GovernedEntity {

    public enum Level { EACH, INNER, CASE, PALLET, OTHER }

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "package_code", nullable = false)
    private String packageCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "package_level", nullable = false)
    private Level packageLevel;

    @Column(name = "base_quantity", nullable = false, precision = 20, scale = 6)
    private BigDecimal baseQuantity;

    @Column(name = "length_mm", precision = 14, scale = 3)
    private BigDecimal lengthMm;

    @Column(name = "width_mm", precision = 14, scale = 3)
    private BigDecimal widthMm;

    @Column(name = "height_mm", precision = 14, scale = 3)
    private BigDecimal heightMm;

    @Column(name = "gross_weight_g", precision = 16, scale = 3)
    private BigDecimal grossWeightG;

    @Column(name = "net_weight_g", precision = 16, scale = 3)
    private BigDecimal netWeightG;

    protected ItemPackaging() {
    }

    public ItemPackaging(String tenantId) {
        super(tenantId);
    }

    public void update(Long itemId, String packageCode, Level packageLevel, BigDecimal baseQuantity, BigDecimal lengthMm, BigDecimal widthMm, BigDecimal heightMm, BigDecimal grossWeightG, BigDecimal netWeightG) {
        this.itemId = itemId;
        this.packageCode = packageCode;
        this.packageLevel = packageLevel;
        this.baseQuantity = baseQuantity;
        this.lengthMm = lengthMm;
        this.widthMm = widthMm;
        this.heightMm = heightMm;
        this.grossWeightG = grossWeightG;
        this.netWeightG = netWeightG;
    }

    public Long getItemId() { return itemId; }
    public String getPackageCode() { return packageCode; }
    public Level getPackageLevel() { return packageLevel; }
    public BigDecimal getBaseQuantity() { return baseQuantity; }
    public BigDecimal getLengthMm() { return lengthMm; }
    public BigDecimal getWidthMm() { return widthMm; }
    public BigDecimal getHeightMm() { return heightMm; }
    public BigDecimal getGrossWeightG() { return grossWeightG; }
    public BigDecimal getNetWeightG() { return netWeightG; }

    public interface Repository extends GovernedRepository<ItemPackaging> {
        java.util.Optional<ItemPackaging> findByTenantIdAndItemIdAndPackageCode(String tenantId, Long itemId, String packageCode);
        java.util.List<ItemPackaging> findByTenantIdAndItemId(String tenantId, Long itemId);
        long countByTenantIdAndItemIdAndLifecycleStatus(String tenantId, Long itemId, GovernedEntity.Lifecycle status);
    }
}
