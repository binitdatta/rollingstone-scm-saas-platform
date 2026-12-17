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
 * When a store is open for customers, fulfils orders or receives deliveries, per weekday in its local time. Windows of
 * one kind on one day never overlap; a window ends on the day it starts.
 */
@Component
public class OperatingWindowHandler extends DetailHandler<StoreOperatingWindow, Requests.OperatingWindowRequest> {

    private final StoreOperatingWindow.Repository repository;
    private final StoreDeliverySchedule.Repository deliveries;
    private final StoreRefs refs;

    public OperatingWindowHandler(Lookups lookups, StoreOperatingWindow.Repository repository, StoreDeliverySchedule.Repository deliveries,
                                  StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.deliveries = deliveries;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.OPERATING_WINDOW; }
    @Override public Class<Requests.OperatingWindowRequest> requestType() { return Requests.OperatingWindowRequest.class; }
    @Override public StoreOperatingWindow.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.number("weekday", "Weekday", true, "1 = Monday .. 7 = Sunday").fixed(),
                FieldSpec.text("opensAt", "Opens (local)", true, "HH:mm, e.g. 08:00"),
                FieldSpec.text("closesAt", "Closes (local)", true, "HH:mm, e.g. 21:00"),
                FieldSpec.options("windowType", "Window type", Rules.WINDOW_TYPES,
                        "CUSTOMER = shoppers, FULFILLMENT = picking orders, RECEIVING = deliveries").fixed());
    }

    @Override
    public StoreOperatingWindow create(String tenantId, Requests.OperatingWindowRequest r) {
        StoreOperatingWindow w = new StoreOperatingWindow(tenantId);
        w.setStoreId(refs.store(tenantId, r.storeCode()).getId());
        w.setWeekday(r.weekday());
        w.setWindowType(Rules.oneOf(r.windowType(), StoreOperatingWindow.WindowType.class, "windowType"));
        fill(w, r);
        return w;
    }

    @Override
    public void apply(StoreOperatingWindow w, Requests.OperatingWindowRequest r) {
        if (!r.weekday().equals(w.getWeekday()) || Rules.oneOf(r.windowType(), StoreOperatingWindow.WindowType.class, "windowType") != w.getWindowType()) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [weekday, windowType]");
        }
        fill(w, r);
        if (w.getWindowType() == StoreOperatingWindow.WindowType.RECEIVING) {
            deliveries.findByTenantIdAndStoreId(w.getTenantId(), w.getStoreId()).stream()
                    .filter(d -> Rules.live(d) && d.getWeekday().equals(w.getWeekday())
                            && Rules.inside(d.getWindowStart(), d.getWindowEnd(), w.getOpensAt(), w.getClosesAt()) == false
                            && Rules.overlaps(d.getWindowStart(), d.getWindowEnd(), w.getOpensAt(), w.getClosesAt())
                            && !coveredByOther(w, d))
                    .findFirst().ifPresent(d -> {
                        throw new ApiException.BusinessRule("DELIVERIES_OUTSIDE_WINDOW", "Delivery slot #" + d.getId() + " ("
                                + d.getWindowStart() + "-" + d.getWindowEnd() + ") would no longer fit the receiving hours; move it first");
                    });
        }
    }

    private boolean coveredByOther(StoreOperatingWindow w, StoreDeliverySchedule d) {
        return repository.findByTenantIdAndStoreId(w.getTenantId(), w.getStoreId()).stream()
                .anyMatch(o -> !o.getId().equals(w.getId()) && Rules.live(o) && o.getWindowType() == w.getWindowType()
                        && o.getWeekday().equals(d.getWeekday()) && Rules.inside(d.getWindowStart(), d.getWindowEnd(), o.getOpensAt(), o.getClosesAt()));
    }

    private void fill(StoreOperatingWindow w, Requests.OperatingWindowRequest r) {
        Rules.window(r.opensAt(), r.closesAt(), "opensAt", "closesAt");
        repository.findByTenantIdAndStoreId(w.getTenantId(), w.getStoreId()).stream()
                .filter(o -> !Objects.equals(o.getId(), w.getId()) && o.getWindowType() == w.getWindowType() && o.getWeekday().equals(w.getWeekday())
                        && (o.getOpensAt().equals(r.opensAt()) || Rules.live(o) && Rules.overlaps(o.getOpensAt(), o.getClosesAt(), r.opensAt(), r.closesAt())))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("WINDOW_OVERLAP", "On " + DayOfWeek.of(w.getWeekday()) + " the store already has " + w.getWindowType()
                            + " hours " + o.getOpensAt() + "-" + o.getClosesAt() + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
                });
        w.setOpensAt(r.opensAt());
        w.setClosesAt(r.closesAt());
    }

    @Override
    protected void describe(StoreOperatingWindow w, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(w.getStoreId()));
        v.put("weekday", w.getWeekday());
        v.put("dayName", DayOfWeek.of(w.getWeekday()).name());
        v.put("opensAt", w.getOpensAt());
        v.put("closesAt", w.getClosesAt());
        v.put("windowType", w.getWindowType().name());
    }

    @Override
    public List<GovernedEntity> parents(StoreOperatingWindow w) {
        return List.of(refs.storeById(w.getStoreId()));
    }

    @Override
    public String summary(StoreOperatingWindow w) {
        return refs.storeCode(w.getStoreId()) + " " + w.getWindowType() + " " + DayOfWeek.of(w.getWeekday()) + " " + w.getOpensAt() + "-" + w.getClosesAt();
    }
}
