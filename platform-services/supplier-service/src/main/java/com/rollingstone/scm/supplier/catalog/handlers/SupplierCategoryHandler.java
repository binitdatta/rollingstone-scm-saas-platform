package com.rollingstone.scm.supplier.catalog.handlers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.supplier.catalog.CodedHandler;
import com.rollingstone.scm.supplier.catalog.DetailHandler;
import com.rollingstone.scm.supplier.catalog.FieldSpec;
import com.rollingstone.scm.supplier.catalog.Lookups;
import com.rollingstone.scm.supplier.catalog.MasterType;
import com.rollingstone.scm.supplier.catalog.Requests;
import com.rollingstone.scm.supplier.common.error.ApiException;
import com.rollingstone.scm.supplier.model.*;
import com.rollingstone.scm.supplier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.supplier.remote.OwnerServices;
import com.rollingstone.scm.supplier.remote.OwnerServices.Ref;

/** Kinds of supplier. Part of the platform template: every tenant starts with the same categories and may add its own. */
@Component
public class SupplierCategoryHandler extends CodedHandler<SupplierCategory, Requests.SimpleRequest> {

    private final SupplierCategory.Repository repository;
    private final Supplier.Repository suppliers;

    public SupplierCategoryHandler(Lookups lookups, SupplierCategory.Repository repository, Supplier.Repository suppliers) {
        super(lookups);
        this.repository = repository;
        this.suppliers = suppliers;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_CATEGORY; }
    @Override public Class<Requests.SimpleRequest> requestType() { return Requests.SimpleRequest.class; }
    @Override public SupplierCategory.Repository repository() { return repository; }
    @Override protected SupplierCategory newEntity(String tenantId, String code) { return new SupplierCategory(tenantId, code); }
    @Override protected List<FieldSpec> typeFields() { return List.of(); }
    @Override protected void applyFields(SupplierCategory e, Requests.SimpleRequest r) { }
    @Override protected void describe(SupplierCategory e, Map<String, Object> v) { }

    @Override
    public long activeDependents(SupplierCategory c) {
        return suppliers.countByTenantIdAndCategoryIdAndLifecycleStatus(c.getTenantId(), c.getId(), Lifecycle.ACTIVE);
    }
}
