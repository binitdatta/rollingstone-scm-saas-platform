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

/** A store format (template type): what shoppers can expect from a hypermarket, a convenience store, a dark store. */
@Component
public class StoreFormatHandler extends CodedHandler<StoreFormat, Requests.SimpleRequest> {

    private final StoreFormat.Repository repository;
    private final RetailStore.Repository stores;

    public StoreFormatHandler(Lookups lookups, StoreFormat.Repository repository, RetailStore.Repository stores) {
        super(lookups);
        this.repository = repository;
        this.stores = stores;
    }

    @Override public MasterType type() { return MasterType.STORE_FORMAT; }
    @Override public Class<Requests.SimpleRequest> requestType() { return Requests.SimpleRequest.class; }
    @Override public StoreFormat.Repository repository() { return repository; }
    @Override protected StoreFormat newEntity(String tenantId, String code) { return new StoreFormat(tenantId, code); }
    @Override protected List<FieldSpec> typeFields() { return List.of(); }
    @Override protected void applyFields(StoreFormat e, Requests.SimpleRequest r) { }
    @Override protected void describe(StoreFormat e, Map<String, Object> v) { }

    @Override
    public long activeDependents(StoreFormat f) {
        return stores.findByTenantIdAndFormatId(f.getTenantId(), f.getId()).stream().filter(GovernedEntity::isActive).count();
    }
}
