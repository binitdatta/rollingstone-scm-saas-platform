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

/** A space in a store (backroom, sales floor, pickup staging, returns cage, cold room) and what it holds. */
@Component
public class StorageAreaHandler extends DetailHandler<StoreStorageArea, Requests.StorageAreaRequest> {

    private final StoreStorageArea.Repository repository;
    private final StoreShelf.Repository shelves;
    private final StorePickupConfiguration.Repository pickups;
    private final StoreRefs refs;

    public StorageAreaHandler(Lookups lookups, StoreStorageArea.Repository repository, StoreShelf.Repository shelves,
                              StorePickupConfiguration.Repository pickups, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.shelves = shelves;
        this.pickups = pickups;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.STORAGE_AREA; }
    @Override public Class<Requests.StorageAreaRequest> requestType() { return Requests.StorageAreaRequest.class; }
    @Override public StoreStorageArea.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the store, e.g. BACK").fixed(),
                FieldSpec.options("areaType", "Area type", List.of("BACKROOM", "SALES_FLOOR", "PICKUP", "RETURNS", "COLD"),
                        "Shelves stand in sales floor, backroom and cold areas; pickup orders wait in a PICKUP area").fixed(),
                FieldSpec.decimal("maxCube", "Max cube (m³)", false, null),
                FieldSpec.decimal("maxWeight", "Max weight (kg)", false, null),
                FieldSpec.number("palletPositions", "Pallet positions", false, "How many pallets fit, e.g. 40 in the backroom"));
    }

    @Override
    public StoreStorageArea create(String tenantId, Requests.StorageAreaRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        repository.findByTenantIdAndStoreIdAndCode(tenantId, store.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("AREA_CODE_EXISTS", "Store " + store.getStoreCode() + " already has area " + r.code()
                    + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
        });
        StoreStorageArea a = new StoreStorageArea(tenantId);
        a.setStoreId(store.getId());
        a.setCode(r.code());
        a.setAreaType(Rules.oneOf(r.areaType(), StoreStorageArea.AreaType.class, "areaType"));
        fill(a, r);
        return a;
    }

    @Override
    public void apply(StoreStorageArea a, Requests.StorageAreaRequest r) {
        if (!r.code().equals(a.getCode()) || Rules.oneOf(r.areaType(), StoreStorageArea.AreaType.class, "areaType") != a.getAreaType()) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [code, areaType]. Shelves and pickup"
                    + " were placed by them; add another area instead");
        }
        fill(a, r);
    }

    private void fill(StoreStorageArea a, Requests.StorageAreaRequest r) {
        a.setMaxCube(r.maxCube());
        a.setMaxWeight(r.maxWeight());
        a.setPalletPositions(r.palletPositions());
    }

    @Override
    protected void describe(StoreStorageArea a, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(a.getStoreId()));
        v.put("code", a.getCode());
        v.put("areaType", a.getAreaType().name());
        v.put("maxCube", Rules.num(a.getMaxCube()));
        v.put("maxWeight", Rules.num(a.getMaxWeight()));
        v.put("palletPositions", a.getPalletPositions());
    }

    @Override
    public List<GovernedEntity> parents(StoreStorageArea a) {
        return List.of(refs.storeById(a.getStoreId()));
    }

    @Override
    public long activeDependents(StoreStorageArea a) {
        return shelves.findByTenantIdAndAreaId(a.getTenantId(), a.getId()).stream().filter(GovernedEntity::isActive).count()
                + pickups.findByTenantIdAndStagingAreaId(a.getTenantId(), a.getId()).stream().filter(GovernedEntity::isActive).count();
    }

    @Override
    public String summary(StoreStorageArea a) {
        return refs.storeCode(a.getStoreId()) + " " + a.getCode() + " (" + a.getAreaType() + ")";
    }
}
