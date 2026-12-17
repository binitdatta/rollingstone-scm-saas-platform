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

/** An assortment of item-service the store carries for a period: which items it ranges. */
@Component
public class AssortmentHandler extends DetailHandler<StoreAssortment, Requests.AssortmentRequest> {

    private final StoreAssortment.Repository repository;
    private final OwnerServices owners;
    private final StoreRefs refs;

    public AssortmentHandler(Lookups lookups, StoreAssortment.Repository repository, OwnerServices owners, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.owners = owners;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.ASSORTMENT; }
    @Override public Class<Requests.AssortmentRequest> requestType() { return Requests.AssortmentRequest.class; }
    @Override public StoreAssortment.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.text("assortmentCode", "Assortment", true, "An assortment in item-service, e.g. STORE-CORE-2026").fixed(),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open"));
    }

    @Override
    public StoreAssortment create(String tenantId, Requests.AssortmentRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        owners.requireActive(tenantId, List.of(Ref.assortment(r.assortmentCode(), "assortmentCode")));
        StoreAssortment a = new StoreAssortment(tenantId);
        a.setStoreId(store.getId());
        a.setAssortmentRef(r.assortmentCode().trim());
        fill(a, r);
        return a;
    }

    @Override
    public void apply(StoreAssortment a, Requests.AssortmentRequest r) {
        if (!r.assortmentCode().trim().equals(a.getAssortmentRef())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [assortmentCode]");
        }
        fill(a, r);
    }

    private void fill(StoreAssortment a, Requests.AssortmentRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        repository.findByTenantIdAndStoreId(a.getTenantId(), a.getStoreId()).stream()
                .filter(o -> !Objects.equals(o.getId(), a.getId()) && o.getAssortmentRef().equals(a.getAssortmentRef())
                        && (o.getValidFrom().equals(r.validFrom()) || Rules.live(o) && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo())))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("ASSORTMENT_OVERLAP", "The store already carries " + o.getAssortmentRef() + " from "
                            + o.getValidFrom() + " (#" + o.getId() + ")");
                });
        a.setValidFrom(r.validFrom());
        a.setValidTo(r.validTo());
    }

    @Override
    protected void describe(StoreAssortment a, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(a.getStoreId()));
        v.put("assortmentCode", a.getAssortmentRef());
        v.put("validFrom", a.getValidFrom());
        v.put("validTo", a.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(StoreAssortment a) {
        return List.of(refs.storeById(a.getStoreId()));
    }

    @Override
    public String summary(StoreAssortment a) {
        return refs.storeCode(a.getStoreId()) + " carries " + a.getAssortmentRef();
    }
}
