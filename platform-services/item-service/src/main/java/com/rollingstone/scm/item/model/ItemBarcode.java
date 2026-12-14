package com.rollingstone.scm.item.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A barcode printed on one packaging level (UPC on the each, GTIN-14 on the case). Unique in the tenant. */
@Entity
@Table(name = "item_barcode")
public class ItemBarcode extends GovernedEntity {

    public enum Symbology { GTIN8, GTIN12, GTIN13, GTIN14, CODE128, OTHER }

    @Column(name = "packaging_id", nullable = false)
    private Long packagingId;

    @Column(name = "barcode", nullable = false)
    private String barcode;

    @Enumerated(EnumType.STRING)
    @Column(name = "symbology", nullable = false)
    private Symbology symbology;

    protected ItemBarcode() {
    }

    public ItemBarcode(String tenantId) {
        super(tenantId);
    }

    public void update(Long packagingId, String barcode, Symbology symbology) {
        this.packagingId = packagingId;
        this.barcode = barcode;
        this.symbology = symbology;
    }

    public Long getPackagingId() { return packagingId; }
    public String getBarcode() { return barcode; }
    public Symbology getSymbology() { return symbology; }

    public interface Repository extends GovernedRepository<ItemBarcode> {
        java.util.Optional<ItemBarcode> findByTenantIdAndBarcode(String tenantId, String barcode);
        java.util.List<ItemBarcode> findByTenantIdAndPackagingIdIn(String tenantId, java.util.Collection<Long> packagingIds);
        long countByTenantIdAndPackagingIdAndLifecycleStatus(String tenantId, Long packagingId, GovernedEntity.Lifecycle status);
    }
}
