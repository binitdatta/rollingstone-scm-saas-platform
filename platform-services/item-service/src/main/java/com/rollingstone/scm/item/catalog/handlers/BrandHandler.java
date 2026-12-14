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

/** A brand products are sold under. Deactivation is refused while ACTIVE products carry it. */
@Component
public class BrandHandler extends CodedHandler<Brand, Requests.SimpleRequest> {

    private final Brand.Repository repository;
    private final Product.Repository products;

    public BrandHandler(Lookups lookups, Brand.Repository repository, Product.Repository products) {
        super(lookups);
        this.repository = repository;
        this.products = products;
    }

    @Override public MasterType type() { return MasterType.BRAND; }
    @Override public Class<Requests.SimpleRequest> requestType() { return Requests.SimpleRequest.class; }
    @Override public Brand.Repository repository() { return repository; }
    @Override protected Brand newEntity(String tenantId, String code) { return new Brand(tenantId, code); }
    @Override protected List<FieldSpec> typeFields() { return List.of(); }
    @Override protected void applyFields(Brand e, Requests.SimpleRequest r) { }
    @Override protected void describe(Brand e, Map<String, Object> v) { }

    @Override
    public long activeDependents(Brand b) {
        return products.countByTenantIdAndBrandIdAndLifecycleStatus(b.getTenantId(), b.getId(), Lifecycle.ACTIVE);
    }
}
