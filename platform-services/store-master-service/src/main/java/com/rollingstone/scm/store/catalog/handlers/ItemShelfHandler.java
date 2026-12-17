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
 * Where an item sits: on which shelf, with how many facings and how many units fit. Placements on a shelf never hold
 * more at once than the shelf's capacity.
 */
@Component
public class ItemShelfHandler extends DetailHandler<StoreItemShelf, Requests.ItemShelfRequest> {

    private final StoreItemShelf.Repository repository;
    private final OwnerServices owners;
    private final StoreRefs refs;

    public ItemShelfHandler(Lookups lookups, StoreItemShelf.Repository repository, OwnerServices owners, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.owners = owners;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.ITEM_SHELF; }
    @Override public Class<Requests.ItemShelfRequest> requestType() { return Requests.ItemShelfRequest.class; }
    @Override public StoreItemShelf.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.text("shelfCode", "Shelf", true, "A shelf of the store").fixed(),
                FieldSpec.text("itemCode", "Item", true, "An item in item-service").fixed(),
                FieldSpec.number("facings", "Facings", true, "Units side by side at the front"),
                FieldSpec.number("capacityEach", "Holds (units)", true, "At least the facings"),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open"));
    }

    @Override
    public StoreItemShelf create(String tenantId, Requests.ItemShelfRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        StoreShelf shelf = refs.shelf(store, r.shelfCode());
        owners.requireActive(tenantId, List.of(Ref.item(r.itemCode(), "itemCode")));
        StoreItemShelf p = new StoreItemShelf(tenantId);
        p.setStoreId(store.getId());
        p.setShelfId(shelf.getId());
        p.setItemRef(r.itemCode().trim());
        fill(p, r);
        return p;
    }

    @Override
    public void apply(StoreItemShelf p, Requests.ItemShelfRequest r) {
        if (!r.itemCode().trim().equals(p.getItemRef()) || !refs.shelf(refs.storeById(p.getStoreId()), r.shelfCode()).getId().equals(p.getShelfId())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [shelfCode, itemCode]. End this placement"
                    + " and place the item again");
        }
        fill(p, r);
    }

    private void fill(StoreItemShelf p, Requests.ItemShelfRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        if (r.facings() > r.capacityEach()) {
            throw new ApiException.BusinessRule("FACINGS_EXCEED_CAPACITY", r.facings() + " facings need room for at least " + r.facings()
                    + " units; capacityEach is " + r.capacityEach());
        }
        List<StoreItemShelf> onShelf = repository.findByTenantIdAndShelfId(p.getTenantId(), p.getShelfId()).stream()
                .filter(o -> !Objects.equals(o.getId(), p.getId())).toList();
        onShelf.stream().filter(o -> o.getItemRef().equals(p.getItemRef()) && (o.getValidFrom().equals(r.validFrom())
                        || Rules.live(o) && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo())))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("ITEM_SHELF_OVERLAP", "Item " + p.getItemRef() + " is already on this shelf from "
                            + o.getValidFrom() + " (#" + o.getId() + "); change that placement instead");
                });
        List<Rules.Load> loads = new ArrayList<>(onShelf.stream().filter(Rules::live)
                .map(o -> new Rules.Load(o.getValidFrom(), o.getValidTo(), o.getCapacityEach())).toList());
        loads.add(new Rules.Load(r.validFrom(), r.validTo(), r.capacityEach()));
        StoreShelf shelf = refs.shelfById(p.getShelfId());
        long peak = Rules.peakLoad(loads);
        if (peak > shelf.getCapacityEach()) {
            throw new ApiException.BusinessRule("SHELF_OVER_CAPACITY", "Shelf " + shelf.getShelfCode() + " holds " + shelf.getCapacityEach()
                    + " units; with this placement it would hold " + peak + " at once");
        }
        p.setFacings(r.facings());
        p.setCapacityEach(r.capacityEach());
        p.setValidFrom(r.validFrom());
        p.setValidTo(r.validTo());
    }

    @Override
    protected void describe(StoreItemShelf p, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(p.getStoreId()));
        v.put("shelfCode", refs.shelfCode(p.getShelfId()));
        v.put("itemCode", p.getItemRef());
        v.put("facings", p.getFacings());
        v.put("capacityEach", p.getCapacityEach());
        v.put("validFrom", p.getValidFrom());
        v.put("validTo", p.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(StoreItemShelf p) {
        return List.of(refs.storeById(p.getStoreId()), refs.shelfById(p.getShelfId()));
    }

    @Override
    public String summary(StoreItemShelf p) {
        return refs.storeCode(p.getStoreId()) + " " + p.getItemRef() + " on " + refs.shelfCode(p.getShelfId());
    }
}
