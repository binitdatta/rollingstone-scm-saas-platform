package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;

/** A space in a store: backroom, sales floor, pickup staging, returns or cold room, with its limits. */
@Entity
@Table(name = "store_storage_area")
public class StoreStorageArea extends GovernedEntity {

    public enum AreaType { BACKROOM, SALES_FLOOR, PICKUP, RETURNS, COLD }

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "code", nullable = false)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "area_type", nullable = false)
    private AreaType areaType;

    @Column(name = "max_cube", precision = 20, scale = 6)
    private BigDecimal maxCube;

    @Column(name = "max_weight", precision = 20, scale = 6)
    private BigDecimal maxWeight;

    @Column(name = "pallet_positions", columnDefinition = "int unsigned")
    private Integer palletPositions;

    protected StoreStorageArea() {
    }

    public StoreStorageArea(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public AreaType getAreaType() { return areaType; }
    public void setAreaType(AreaType areaType) { this.areaType = areaType; }
    public BigDecimal getMaxCube() { return maxCube; }
    public void setMaxCube(BigDecimal maxCube) { this.maxCube = maxCube; }
    public BigDecimal getMaxWeight() { return maxWeight; }
    public void setMaxWeight(BigDecimal maxWeight) { this.maxWeight = maxWeight; }
    public Integer getPalletPositions() { return palletPositions; }
    public void setPalletPositions(Integer palletPositions) { this.palletPositions = palletPositions; }

    public interface Repository extends GovernedRepository<StoreStorageArea> {
        java.util.List<StoreStorageArea> findByTenantIdAndStoreId(String tenantId, Long storeId);
        java.util.Optional<StoreStorageArea> findByTenantIdAndStoreIdAndCode(String tenantId, Long storeId, String code);
    }
}
