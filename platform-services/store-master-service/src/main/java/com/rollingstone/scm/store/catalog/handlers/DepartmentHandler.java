package com.rollingstone.scm.store.catalog.handlers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.store.catalog.CodedHandler;
import com.rollingstone.scm.store.catalog.DetailHandler;
import com.rollingstone.scm.store.catalog.FieldSpec;
import com.rollingstone.scm.store.catalog.Lookups;
import com.rollingstone.scm.store.catalog.MasterType;
import com.rollingstone.scm.store.catalog.Requests;
import com.rollingstone.scm.store.catalog.TypeHandler;
import com.rollingstone.scm.store.common.error.ApiException;
import com.rollingstone.scm.store.model.*;
import com.rollingstone.scm.store.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.store.remote.OwnerServices;
import com.rollingstone.scm.store.remote.OwnerServices.Ref;

/** A department of a store (grocery, fresh, household), in the order a shopper walks them. */
@Component
public class DepartmentHandler extends DetailHandler<StoreDepartment, Requests.DepartmentRequest> {

    private final StoreDepartment.Repository repository;
    private final StoreShelf.Repository shelves;
    private final StoreRefs refs;

    public DepartmentHandler(Lookups lookups, StoreDepartment.Repository repository, StoreShelf.Repository shelves, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.shelves = shelves;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.DEPARTMENT; }
    @Override public Class<Requests.DepartmentRequest> requestType() { return Requests.DepartmentRequest.class; }
    @Override public StoreDepartment.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the store, e.g. FRESH").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.number("sequenceNo", "Walk order", true, "1 = first from the entrance"));
    }

    @Override
    public StoreDepartment create(String tenantId, Requests.DepartmentRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        repository.findByTenantIdAndStoreIdAndCode(tenantId, store.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("DEPARTMENT_CODE_EXISTS", "Store " + store.getStoreCode() + " already has department " + r.code()
                    + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
        });
        StoreDepartment d = new StoreDepartment(tenantId);
        d.setStoreId(store.getId());
        d.setCode(r.code());
        fill(d, r);
        return d;
    }

    @Override
    public void apply(StoreDepartment d, Requests.DepartmentRequest r) {
        if (!r.code().equals(d.getCode())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [code]");
        }
        fill(d, r);
    }

    private void fill(StoreDepartment d, Requests.DepartmentRequest r) {
        d.setName(r.name().trim());
        d.setSequenceNo(r.sequenceNo());
    }

    @Override
    protected void describe(StoreDepartment d, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(d.getStoreId()));
        v.put("code", d.getCode());
        v.put("name", d.getName());
        v.put("sequenceNo", d.getSequenceNo());
    }

    @Override
    public List<GovernedEntity> parents(StoreDepartment d) {
        return List.of(refs.storeById(d.getStoreId()));
    }

    @Override
    public long activeDependents(StoreDepartment d) {
        return shelves.findByTenantIdAndDepartmentId(d.getTenantId(), d.getId()).stream().filter(GovernedEntity::isActive).count();
    }

    @Override
    public String summary(StoreDepartment d) {
        return refs.storeCode(d.getStoreId()) + " " + d.getCode() + " - " + d.getName();
    }
}
