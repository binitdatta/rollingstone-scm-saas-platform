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

/**
 * The merchandise hierarchy (department > category > class > subclass): a tree of at most four levels. Products hang
 * on leaves only, so a category that holds products cannot get sub-categories, and moving a category may neither
 * create a cycle nor make the tree deeper than four levels.
 */
@Component
public class MerchandiseCategoryHandler extends CodedHandler<MerchandiseCategory, Requests.MerchandiseCategoryRequest> {

    public static final int MAX_DEPTH = 4;

    private final MerchandiseCategory.Repository repository;
    private final Product.Repository products;

    public MerchandiseCategoryHandler(Lookups lookups, MerchandiseCategory.Repository repository, Product.Repository products) {
        super(lookups);
        this.repository = repository;
        this.products = products;
    }

    @Override public MasterType type() { return MasterType.MERCHANDISE_CATEGORY; }
    @Override public Class<Requests.MerchandiseCategoryRequest> requestType() { return Requests.MerchandiseCategoryRequest.class; }
    @Override public MerchandiseCategory.Repository repository() { return repository; }
    @Override protected MerchandiseCategory newEntity(String tenantId, String code) { return new MerchandiseCategory(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(FieldSpec.ref("parentCode", "Parent category", MasterType.MERCHANDISE_CATEGORY,
                "Empty for a department (top level). At most " + MAX_DEPTH + " levels; products hang on the lowest level").optional());
    }

    @Override
    protected void applyFields(MerchandiseCategory c, Requests.MerchandiseCategoryRequest r) {
        Long parentId = null;
        if (r.parentCode() != null && !r.parentCode().isBlank()) {
            MerchandiseCategory parent = lookups.require(repository, c.getTenantId(), r.parentCode(), type(), "parentCode");
            Map<Long, MerchandiseCategory> all = new java.util.HashMap<>();
            repository.findByTenantId(c.getTenantId()).forEach(x -> all.put(x.getId(), x));
            int depth = 1;
            for (MerchandiseCategory p = parent; p != null; p = p.getParentId() == null ? null : all.get(p.getParentId()), depth++) {
                if (c.getId() != null && p.getId().equals(c.getId())) {
                    throw new ApiException.BusinessRule("HIERARCHY_CYCLE", "Category " + parent.getCode()
                            + " is below " + c.getCode() + "; a category cannot be placed under its own sub-category");
                }
            }
            int below = c.getId() == null ? 0 : height(c.getId(), all);
            if (depth + below > MAX_DEPTH) {
                throw new ApiException.BusinessRule("CATEGORY_TOO_DEEP", "Under " + parent.getCode() + " this category would be on level "
                        + depth + (below > 0 ? " with " + below + " level(s) below it" : "") + "; the hierarchy has at most " + MAX_DEPTH + " levels");
            }
            if (!parent.getId().equals(c.getParentId())
                    && products.countByTenantIdAndCategoryIdAndLifecycleStatusIn(c.getTenantId(), parent.getId(), Rules.LIVE) > 0) {
                throw new ApiException.BusinessRule("CATEGORY_HAS_PRODUCTS", "Category " + parent.getCode()
                        + " holds products; products hang on the lowest level only, so it cannot get sub-categories. Move its products first");
            }
            parentId = parent.getId();
        }
        c.update(parentId);
    }

    /** Levels below a category (0 for a leaf). */
    static int height(Long id, Map<Long, MerchandiseCategory> all) {
        int h = 0;
        for (MerchandiseCategory x : all.values()) {
            if (id.equals(x.getParentId()) && Rules.live(x)) {
                h = Math.max(h, 1 + height(x.getId(), all));
            }
        }
        return h;
    }

    @Override
    protected void describe(MerchandiseCategory c, Map<String, Object> v) {
        v.put("parentCode", lookups.code(repository, c.getParentId()));
    }

    @Override
    public List<GovernedEntity> parents(MerchandiseCategory c) {
        return c.getParentId() == null ? List.of() : List.of(repository.findById(c.getParentId()).orElseThrow());
    }

    @Override
    public long activeDependents(MerchandiseCategory c) {
        return repository.countByTenantIdAndParentIdAndLifecycleStatus(c.getTenantId(), c.getId(), Lifecycle.ACTIVE)
                + products.countByTenantIdAndCategoryIdAndLifecycleStatus(c.getTenantId(), c.getId(), Lifecycle.ACTIVE);
    }
}
