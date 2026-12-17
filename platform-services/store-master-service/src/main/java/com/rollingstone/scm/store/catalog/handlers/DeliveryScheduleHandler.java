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
 * A standing delivery slot: on a weekday, from one of the store's supply sources, inside the store's RECEIVING hours.
 * The store has one back door: slots never overlap, whichever source they come from.
 */
@Component
public class DeliveryScheduleHandler extends DetailHandler<StoreDeliverySchedule, Requests.DeliveryScheduleRequest> {

    private final StoreDeliverySchedule.Repository repository;
    private final StoreSupplySource.Repository sources;
    private final StoreOperatingWindow.Repository windows;
    private final StoreRefs refs;

    public DeliveryScheduleHandler(Lookups lookups, StoreDeliverySchedule.Repository repository, StoreSupplySource.Repository sources,
                                   StoreOperatingWindow.Repository windows, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.sources = sources;
        this.windows = windows;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.DELIVERY_SCHEDULE; }
    @Override public Class<Requests.DeliveryScheduleRequest> requestType() { return Requests.DeliveryScheduleRequest.class; }
    @Override public StoreDeliverySchedule.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.text("sourceFacilityCode", "From", true, "One of the store's supply sources").fixed(),
                FieldSpec.number("weekday", "Weekday", true, "1 = Monday .. 7 = Sunday"),
                FieldSpec.text("windowStart", "Arrives from (local)", true, "HH:mm, inside receiving hours"),
                FieldSpec.text("windowEnd", "Arrives by (local)", true, "HH:mm"),
                FieldSpec.text("routeCode", "Route", false, "The transport plan's route, e.g. CHI-R07"),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open"));
    }

    @Override
    public StoreDeliverySchedule create(String tenantId, Requests.DeliveryScheduleRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        StoreDeliverySchedule d = new StoreDeliverySchedule(tenantId);
        d.setStoreId(store.getId());
        d.setSourceFacilityRef(r.sourceFacilityCode().trim());
        fill(d, r);
        return d;
    }

    @Override
    public void apply(StoreDeliverySchedule d, Requests.DeliveryScheduleRequest r) {
        if (!r.sourceFacilityCode().trim().equals(d.getSourceFacilityRef())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [sourceFacilityCode]");
        }
        fill(d, r);
    }

    private void fill(StoreDeliverySchedule d, Requests.DeliveryScheduleRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        Rules.window(r.windowStart(), r.windowEnd(), "windowStart", "windowEnd");
        boolean supplying = sources.findByTenantIdAndStoreId(d.getTenantId(), d.getStoreId()).stream()
                .anyMatch(s -> Rules.live(s) && s.getSourceFacilityRef().equals(d.getSourceFacilityRef())
                        && Rules.overlaps(s.getValidFrom(), s.getValidTo(), r.validFrom(), r.validTo()));
        if (!supplying) {
            throw new ApiException.BusinessRule("SOURCE_NOT_SUPPLYING", d.getSourceFacilityRef() + " is not a supply source of store "
                    + refs.storeCode(d.getStoreId()) + " in that period; add the supply source first");
        }
        List<StoreOperatingWindow> receiving = windows.findByTenantIdAndStoreId(d.getTenantId(), d.getStoreId()).stream()
                .filter(w -> Rules.live(w) && w.getWindowType() == StoreOperatingWindow.WindowType.RECEIVING && w.getWeekday().equals(r.weekday()))
                .toList();
        if (receiving.stream().noneMatch(w -> Rules.inside(r.windowStart(), r.windowEnd(), w.getOpensAt(), w.getClosesAt()))) {
            throw new ApiException.BusinessRule("OUTSIDE_RECEIVING_HOURS", "On " + DayOfWeek.of(r.weekday()) + " the store receives "
                    + (receiving.isEmpty() ? "no deliveries" : receiving.stream().map(w -> w.getOpensAt() + "-" + w.getClosesAt()).toList())
                    + "; " + r.windowStart() + "-" + r.windowEnd() + " does not fit");
        }
        repository.findByTenantIdAndStoreId(d.getTenantId(), d.getStoreId()).stream()
                .filter(o -> !Objects.equals(o.getId(), d.getId()) && Rules.live(o) && o.getWeekday().equals(r.weekday())
                        && Rules.overlaps(o.getWindowStart(), o.getWindowEnd(), r.windowStart(), r.windowEnd())
                        && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("DELIVERY_OVERLAP", "On " + DayOfWeek.of(r.weekday()) + " " + o.getSourceFacilityRef()
                            + " already delivers " + o.getWindowStart() + "-" + o.getWindowEnd() + " (#" + o.getId() + "); the store unloads one truck at a time");
                });
        d.setWeekday(r.weekday());
        d.setWindowStart(r.windowStart());
        d.setWindowEnd(r.windowEnd());
        d.setRouteRef(Rules.upper(r.routeCode()));
        d.setValidFrom(r.validFrom());
        d.setValidTo(r.validTo());
    }

    @Override
    protected void describe(StoreDeliverySchedule d, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(d.getStoreId()));
        v.put("sourceFacilityCode", d.getSourceFacilityRef());
        v.put("weekday", d.getWeekday());
        v.put("dayName", DayOfWeek.of(d.getWeekday()).name());
        v.put("windowStart", d.getWindowStart());
        v.put("windowEnd", d.getWindowEnd());
        v.put("routeCode", d.getRouteRef());
        v.put("validFrom", d.getValidFrom());
        v.put("validTo", d.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(StoreDeliverySchedule d) {
        return List.of(refs.storeById(d.getStoreId()));
    }

    @Override
    public String summary(StoreDeliverySchedule d) {
        return refs.storeCode(d.getStoreId()) + " " + DayOfWeek.of(d.getWeekday()) + " " + d.getWindowStart() + " from " + d.getSourceFacilityRef();
    }
}
