package com.rollingstone.scm.item.catalog.handlers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.item.catalog.CodedHandler;
import com.rollingstone.scm.item.catalog.DetailHandler;
import com.rollingstone.scm.item.catalog.FieldSpec;
import com.rollingstone.scm.item.catalog.Lookups;
import com.rollingstone.scm.item.catalog.MasterType;
import com.rollingstone.scm.item.catalog.Requests;
import com.rollingstone.scm.item.common.error.ApiException;
import com.rollingstone.scm.item.model.*;
import com.rollingstone.scm.item.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.item.remote.OwnerServices;
import com.rollingstone.scm.item.remote.OwnerServices.Ref;

/** A product (style / family) in a leaf category, optionally under a brand; its items are the sellable variants. */
@Component
public class ProductHandler extends CodedHandler<Product, Requests.ProductRequest> {

    private final Product.Repository repository;
    private final MerchandiseCategory.Repository categories;
    private final Brand.Repository brands;
    private final Item.Repository items;

    public ProductHandler(Lookups lookups, Product.Repository repository, MerchandiseCategory.Repository categories,
                          Brand.Repository brands, Item.Repository items) {
        super(lookups);
        this.repository = repository;
        this.categories = categories;
        this.brands = brands;
        this.items = items;
    }

    @Override public MasterType type() { return MasterType.PRODUCT; }
    @Override public Class<Requests.ProductRequest> requestType() { return Requests.ProductRequest.class; }
    @Override public Product.Repository repository() { return repository; }
    @Override protected Product newEntity(String tenantId, String code) { return new Product(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.ref("categoryCode", "Merchandise category", MasterType.MERCHANDISE_CATEGORY, "A lowest-level category (no sub-categories)"),
                FieldSpec.ref("brandCode", "Brand", MasterType.BRAND, null).optional(),
                FieldSpec.options("productType", "Product type", Rules.PRODUCT_TYPES, null));
    }

    @Override
    protected void applyFields(Product p, Requests.ProductRequest r) {
        MerchandiseCategory c = lookups.require(categories, p.getTenantId(), r.categoryCode(), MasterType.MERCHANDISE_CATEGORY, "categoryCode");
        if (categories.countByTenantIdAndParentIdAndLifecycleStatusIn(p.getTenantId(), c.getId(), Rules.LIVE) > 0) {
            throw new ApiException.BusinessRule("CATEGORY_NOT_LEAF", "Category " + c.getCode()
                    + " has sub-categories; products hang on the lowest level of the hierarchy");
        }
        Long brandId = r.brandCode() == null || r.brandCode().isBlank() ? null
                : lookups.require(brands, p.getTenantId(), r.brandCode(), MasterType.BRAND, "brandCode").getId();
        p.update(c.getId(), brandId, Rules.oneOf(r.productType(), Rules.PRODUCT_TYPES, "productType"));
    }

    @Override
    protected void describe(Product p, Map<String, Object> v) {
        v.put("categoryCode", lookups.code(categories, p.getCategoryId()));
        v.put("brandCode", lookups.code(brands, p.getBrandId()));
        v.put("productType", p.getProductType());
    }

    @Override
    public List<GovernedEntity> parents(Product p) {
        List<GovernedEntity> l = new ArrayList<>();
        l.add(categories.findById(p.getCategoryId()).orElseThrow());
        if (p.getBrandId() != null) {
            l.add(brands.findById(p.getBrandId()).orElseThrow());
        }
        return l;
    }

    @Override
    public long activeDependents(Product p) {
        return items.countByTenantIdAndProductIdAndLifecycleStatus(p.getTenantId(), p.getId(), Lifecycle.ACTIVE);
    }
}
