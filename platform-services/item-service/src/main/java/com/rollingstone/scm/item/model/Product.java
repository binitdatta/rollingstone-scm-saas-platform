package com.rollingstone.scm.item.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A product family (style): the items are its sellable variants (size, colour, pack). */
@Entity
@Table(name = "product")
public class Product extends CodedEntity {

    @Column(name = "category_id", nullable = false)
    private Long categoryId;

    @Column(name = "brand_id")
    private Long brandId;

    @Column(name = "product_type", nullable = false)
    private String productType;

    protected Product() {
    }

    public Product(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Long categoryId, Long brandId, String productType) {
        this.categoryId = categoryId;
        this.brandId = brandId;
        this.productType = productType;
    }

    public Long getCategoryId() { return categoryId; }
    public Long getBrandId() { return brandId; }
    public String getProductType() { return productType; }

    public interface Repository extends CodedRepository<Product> {
        long countByTenantIdAndCategoryIdAndLifecycleStatus(String tenantId, Long categoryId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndCategoryIdAndLifecycleStatusIn(String tenantId, Long categoryId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
        long countByTenantIdAndBrandIdAndLifecycleStatus(String tenantId, Long brandId, GovernedEntity.Lifecycle status);
    }
}
