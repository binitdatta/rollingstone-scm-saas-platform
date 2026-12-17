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
 * A day a store keeps other hours than its week says: closed for a holiday or a stocktake, or open shorter or longer.
 * One per day and window type; days that have passed are history and cannot be added.
 */
@Component
public class CalendarExceptionHandler extends DetailHandler<StoreCalendarException, Requests.CalendarExceptionRequest> {

    private final StoreCalendarException.Repository repository;
    private final StoreRefs refs;
    private final Clock clock;

    public CalendarExceptionHandler(Lookups lookups, StoreCalendarException.Repository repository, StoreRefs refs, Clock clock) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.CALENDAR_EXCEPTION; }
    @Override public Class<Requests.CalendarExceptionRequest> requestType() { return Requests.CalendarExceptionRequest.class; }
    @Override public StoreCalendarException.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.of("exceptionDate", "Date", "DATE", true, null).fixed(),
                FieldSpec.options("windowType", "Window type", Rules.WINDOW_TYPES, null).fixed(),
                FieldSpec.bool("closed", "Closed all day", "Leave the times empty when closed"),
                FieldSpec.text("opensAt", "Opens (local)", false, "HH:mm, when open that day"),
                FieldSpec.text("closesAt", "Closes (local)", false, "HH:mm, when open that day"));
    }

    @Override
    public StoreCalendarException create(String tenantId, Requests.CalendarExceptionRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        String type = Rules.oneOf(r.windowType(), Rules.WINDOW_TYPES, "windowType");
        if (r.exceptionDate().isBefore(LocalDate.now(clock))) {
            throw new ApiException.BusinessRule("DATE_IN_PAST", "exceptionDate " + r.exceptionDate() + " has passed: exceptions are for coming days");
        }
        repository.findByTenantIdAndStoreId(tenantId, store.getId()).stream()
                .filter(o -> o.getExceptionDate().equals(r.exceptionDate()) && o.getWindowType().equals(type)).findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("EXCEPTION_EXISTS", "Store " + store.getStoreCode() + " already has " + type + " hours for "
                            + r.exceptionDate() + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
                });
        StoreCalendarException e = new StoreCalendarException(tenantId);
        e.setStoreId(store.getId());
        e.setExceptionDate(r.exceptionDate());
        e.setWindowType(type);
        fill(e, r);
        return e;
    }

    @Override
    public void apply(StoreCalendarException e, Requests.CalendarExceptionRequest r) {
        if (!r.exceptionDate().equals(e.getExceptionDate()) || !Rules.oneOf(r.windowType(), Rules.WINDOW_TYPES, "windowType").equals(e.getWindowType())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [exceptionDate, windowType]");
        }
        fill(e, r);
    }

    private void fill(StoreCalendarException e, Requests.CalendarExceptionRequest r) {
        if (r.closed()) {
            if (r.opensAt() != null || r.closesAt() != null) {
                throw new ApiException.BusinessRule("TIMES_NOT_ALLOWED", "A closed day has no opening times");
            }
        } else {
            if (r.opensAt() == null || r.closesAt() == null) {
                throw new ApiException.BusinessRule("TIMES_REQUIRED", "A day with other hours needs opensAt and closesAt (or closed = true)");
            }
            Rules.window(r.opensAt(), r.closesAt(), "opensAt", "closesAt");
        }
        e.setIsClosed(r.closed());
        e.setOpensAt(r.closed() ? null : r.opensAt());
        e.setClosesAt(r.closed() ? null : r.closesAt());
    }

    @Override
    protected void describe(StoreCalendarException e, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(e.getStoreId()));
        v.put("exceptionDate", e.getExceptionDate());
        v.put("windowType", e.getWindowType());
        v.put("closed", e.isClosed());
        v.put("opensAt", e.getOpensAt());
        v.put("closesAt", e.getClosesAt());
    }

    @Override
    public List<GovernedEntity> parents(StoreCalendarException e) {
        return List.of(refs.storeById(e.getStoreId()));
    }

    @Override
    public String summary(StoreCalendarException e) {
        return refs.storeCode(e.getStoreId()) + " " + e.getWindowType() + " " + e.getExceptionDate()
                + (e.isClosed() ? " closed" : " " + e.getOpensAt() + "-" + e.getClosesAt());
    }
}
