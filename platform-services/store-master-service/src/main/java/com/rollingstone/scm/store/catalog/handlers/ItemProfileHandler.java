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
 * How much of an item a store keeps: min and max stock, what must be on show (presentation), when to reorder and in
 * which multiples. A case-only item is ordered in whole cases, so the multiple is a multiple of its case pack.
 */
@Component
public class ItemProfileHandler extends DetailHandler<StoreItemProfile, Requests.ItemProfileRequest> {

    private final StoreItemProfile.Repository repository;
    private final OwnerServices owners;
    private final StoreRefs refs;

    public ItemProfileHandler(Lookups lookups, StoreItemProfile.Repository repository, OwnerServices owners, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.owners = owners;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.ITEM_PROFILE; }
    @Override public Class<Requests.ItemProfileRequest> requestType() { return Requests.ItemProfileRequest.class; }
    @Override public StoreItemProfile.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.text("itemCode", "Item", true, "An item in item-service").fixed(),
                FieldSpec.decimal("minStock", "Min stock", true, "In base units"),
                FieldSpec.decimal("maxStock", "Max stock", true, "Order up to this"),
                FieldSpec.decimal("presentationStock", "Presentation stock", true, "What the shelf must show; at most max"),
                FieldSpec.decimal("reorderPoint", "Reorder point", true, "Between min and max"),
                FieldSpec.decimal("orderMultiple", "Order multiple", true, "e.g. 12 for a case of 12"),
                FieldSpec.bool("caseOnly", "Whole cases only", "The multiple must then be a multiple of the case pack"),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open"));
    }

    @Override
    public StoreItemProfile create(String tenantId, Requests.ItemProfileRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        owners.requireActive(tenantId, List.of(Ref.item(r.itemCode(), "itemCode")));
        StoreItemProfile p = new StoreItemProfile(tenantId);
        p.setStoreId(store.getId());
        p.setItemRef(r.itemCode().trim());
        fill(p, r);
        return p;
    }

    @Override
    public void apply(StoreItemProfile p, Requests.ItemProfileRequest r) {
        if (!r.itemCode().trim().equals(p.getItemRef())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [itemCode]");
        }
        fill(p, r);
    }

    private void fill(StoreItemProfile p, Requests.ItemProfileRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        if (r.maxStock().compareTo(r.minStock()) < 0 || r.maxStock().signum() == 0) {
            throw new ApiException.BusinessRule("INVALID_STOCK_LEVELS", "maxStock (" + Rules.plain(r.maxStock()) + ") must be above zero and at least minStock ("
                    + Rules.plain(r.minStock()) + ")");
        }
        if (r.reorderPoint().compareTo(r.minStock()) < 0 || r.reorderPoint().compareTo(r.maxStock()) >= 0) {
            throw new ApiException.BusinessRule("REORDER_POINT_OUTSIDE_RANGE", "reorderPoint (" + Rules.plain(r.reorderPoint()) + ") must be at least minStock ("
                    + Rules.plain(r.minStock()) + ") and below maxStock (" + Rules.plain(r.maxStock()) + ")");
        }
        if (r.presentationStock().compareTo(r.maxStock()) > 0) {
            throw new ApiException.BusinessRule("PRESENTATION_ABOVE_MAX", "presentationStock (" + Rules.plain(r.presentationStock())
                    + ") is more than the store may hold (maxStock " + Rules.plain(r.maxStock()) + ")");
        }
        if (r.caseOnly()) {
            owners.itemUnits(p.getTenantId(), p.getItemRef()).ifPresent(units -> {
                BigDecimal casePack = units.casePack().orElseThrow(() -> new ApiException.BusinessRule("NO_CASE_PACK", "Item " + p.getItemRef()
                        + " has no ACTIVE CASE packaging in item-service; it cannot be ordered in whole cases"));
                if (!Rules.multipleOf(r.orderMultiple(), casePack)) {
                    throw new ApiException.BusinessRule("CASE_PACK_MISMATCH", "Item " + p.getItemRef() + " comes " + Rules.plain(casePack)
                            + " to a case; orderMultiple " + Rules.plain(r.orderMultiple()) + " is not whole cases");
                }
            });
        }
        repository.findByTenantIdAndStoreIdAndItemRef(p.getTenantId(), p.getStoreId(), p.getItemRef()).stream()
                .filter(o -> !Objects.equals(o.getId(), p.getId()) && (o.getValidFrom().equals(r.validFrom())
                        || Rules.live(o) && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo())))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("ITEM_PROFILE_OVERLAP", "Item " + p.getItemRef() + " already has stock levels here from "
                            + o.getValidFrom() + " (#" + o.getId() + "); end them first");
                });
        p.setMinStock(r.minStock());
        p.setMaxStock(r.maxStock());
        p.setPresentationStock(r.presentationStock());
        p.setReorderPoint(r.reorderPoint());
        p.setOrderMultiple(r.orderMultiple());
        p.setCaseOnly(r.caseOnly());
        p.setValidFrom(r.validFrom());
        p.setValidTo(r.validTo());
    }

    @Override
    protected void describe(StoreItemProfile p, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(p.getStoreId()));
        v.put("itemCode", p.getItemRef());
        v.put("minStock", Rules.num(p.getMinStock()));
        v.put("maxStock", Rules.num(p.getMaxStock()));
        v.put("presentationStock", Rules.num(p.getPresentationStock()));
        v.put("reorderPoint", Rules.num(p.getReorderPoint()));
        v.put("orderMultiple", Rules.num(p.getOrderMultiple()));
        v.put("caseOnly", p.isCaseOnly());
        v.put("validFrom", p.getValidFrom());
        v.put("validTo", p.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(StoreItemProfile p) {
        return List.of(refs.storeById(p.getStoreId()));
    }

    @Override
    public String summary(StoreItemProfile p) {
        return refs.storeCode(p.getStoreId()) + " " + p.getItemRef() + " " + Rules.plain(p.getMinStock()) + "-" + Rules.plain(p.getMaxStock());
    }
}
