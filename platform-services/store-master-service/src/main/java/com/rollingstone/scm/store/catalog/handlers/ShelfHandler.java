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

/**
 * A shelf (gondola bay, cooler door) in a sales floor, backroom or cold area, optionally of a department, and how many
 * units it holds. Its capacity can never drop below what is placed on it.
 */
@Component
public class ShelfHandler extends DetailHandler<StoreShelf, Requests.ShelfRequest> {

    private final StoreShelf.Repository repository;
    private final StoreItemShelf.Repository placements;
    private final StoreRefs refs;

    public ShelfHandler(Lookups lookups, StoreShelf.Repository repository, StoreItemShelf.Repository placements, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.placements = placements;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.SHELF; }
    @Override public Class<Requests.ShelfRequest> requestType() { return Requests.ShelfRequest.class; }
    @Override public StoreShelf.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.text("areaCode", "Area", true, "A SALES_FLOOR, BACKROOM or COLD area of the store").fixed(),
                FieldSpec.text("departmentCode", "Department", false, "A department of the store"),
                FieldSpec.text("shelfCode", "Shelf code", true, "Unique in the store, e.g. A01-03").fixed(),
                FieldSpec.number("capacityEach", "Capacity (units)", true, "At least what is placed on it"));
    }

    @Override
    public StoreShelf create(String tenantId, Requests.ShelfRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        repository.findByTenantIdAndStoreIdAndShelfCode(tenantId, store.getId(), r.shelfCode()).ifPresent(o -> {
            throw new ApiException.Conflict("SHELF_CODE_EXISTS", "Store " + store.getStoreCode() + " already has shelf " + r.shelfCode()
                    + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
        });
        StoreStorageArea area = refs.area(store, r.areaCode(), "areaCode");
        if (!Rules.SHELF_AREAS.contains(area.getAreaType().name())) {
            throw new ApiException.BusinessRule("AREA_NOT_FOR_SHELVES", "Area " + area.getCode() + " is " + area.getAreaType()
                    + "; shelves stand in SALES_FLOOR, BACKROOM or COLD areas");
        }
        StoreShelf s = new StoreShelf(tenantId);
        s.setStoreId(store.getId());
        s.setAreaId(area.getId());
        s.setShelfCode(r.shelfCode());
        fill(s, store, r);
        return s;
    }

    @Override
    public void apply(StoreShelf s, Requests.ShelfRequest r) {
        RetailStore store = refs.storeById(s.getStoreId());
        if (!r.shelfCode().equals(s.getShelfCode()) || !refs.area(store, r.areaCode(), "areaCode").getId().equals(s.getAreaId())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [shelfCode, areaCode]");
        }
        long placed = Rules.peakLoad(placements.findByTenantIdAndShelfId(s.getTenantId(), s.getId()).stream().filter(Rules::live)
                .map(p -> new Rules.Load(p.getValidFrom(), p.getValidTo(), p.getCapacityEach())).toList());
        if (r.capacityEach() < placed) {
            throw new ApiException.BusinessRule("CAPACITY_BELOW_PLACEMENTS", "Items placed on shelf " + s.getShelfCode() + " take up to " + placed
                    + " units at once; capacity " + r.capacityEach() + " is too small. Move or archive placements first");
        }
        fill(s, store, r);
    }

    private void fill(StoreShelf s, RetailStore store, Requests.ShelfRequest r) {
        String dept = blankToNull(r.departmentCode());
        s.setDepartmentId(dept == null ? null : refs.department(store, dept).getId());
        s.setCapacityEach(r.capacityEach());
    }

    @Override
    protected void describe(StoreShelf s, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(s.getStoreId()));
        v.put("areaCode", refs.areaCode(s.getAreaId()));
        v.put("departmentCode", refs.departmentCode(s.getDepartmentId()));
        v.put("shelfCode", s.getShelfCode());
        v.put("capacityEach", s.getCapacityEach());
    }

    @Override
    public List<GovernedEntity> parents(StoreShelf s) {
        List<GovernedEntity> p = new ArrayList<>(List.of(refs.storeById(s.getStoreId()), refs.areaById(s.getAreaId())));
        refs.departmentById(s.getDepartmentId()).ifPresent(p::add);
        return p;
    }

    @Override
    public long activeDependents(StoreShelf s) {
        return placements.findByTenantIdAndShelfId(s.getTenantId(), s.getId()).stream().filter(GovernedEntity::isActive).count();
    }

    @Override
    public String summary(StoreShelf s) {
        return refs.storeCode(s.getStoreId()) + " shelf " + s.getShelfCode();
    }
}
