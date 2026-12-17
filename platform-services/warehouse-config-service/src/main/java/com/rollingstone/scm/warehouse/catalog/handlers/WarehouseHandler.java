package com.rollingstone.scm.warehouse.catalog.handlers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouse.catalog.CodedHandler;
import com.rollingstone.scm.warehouse.catalog.DetailHandler;
import com.rollingstone.scm.warehouse.catalog.FieldSpec;
import com.rollingstone.scm.warehouse.catalog.Lookups;
import com.rollingstone.scm.warehouse.catalog.MasterType;
import com.rollingstone.scm.warehouse.catalog.Requests;
import com.rollingstone.scm.warehouse.common.error.ApiException;
import com.rollingstone.scm.warehouse.model.*;
import com.rollingstone.scm.warehouse.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.warehouse.remote.OwnerServices;
import com.rollingstone.scm.warehouse.remote.OwnerServices.Ref;

/**
 * The WMS configuration of one facility. The facility is checked with enterprise-service (one warehouse per facility),
 * the business calendar with reference-data-service. The time zone is an IANA id: shifts, wave cut-offs and strategy
 * dates are local to the building.
 */
@Component
public class WarehouseHandler extends CodedHandler<Warehouse, Requests.WarehouseRequest> {

    private final Warehouse.Repository repository;
    private final OwnerServices owners;
    private final WarehouseDependents dependents;

    public WarehouseHandler(Lookups lookups, Warehouse.Repository repository, OwnerServices owners, WarehouseDependents dependents) {
        super(lookups);
        this.repository = repository;
        this.owners = owners;
        this.dependents = dependents;
    }

    @Override public MasterType type() { return MasterType.WAREHOUSE; }
    @Override public Class<Requests.WarehouseRequest> requestType() { return Requests.WarehouseRequest.class; }
    @Override public Warehouse.Repository repository() { return repository; }
    @Override protected Warehouse newEntity(String tenantId, String code) { return new Warehouse(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.text("facilityCode", "Facility", true, "From enterprise data, e.g. DC-CHI. One warehouse per facility.").locked(),
                FieldSpec.text("calendarCode", "Business calendar", false, "From reference data, e.g. US-WAREHOUSE-6D"),
                FieldSpec.of("timeZone", "Time zone", "TIMEZONE", true, "IANA id, e.g. America/Chicago"));
    }

    @Override
    protected void applyFields(Warehouse w, Requests.WarehouseRequest r) {
        String facility = WarehouseRefs.norm(r.facilityCode());
        repository.findByTenantIdAndFacilityRef(w.getTenantId(), facility)
                .filter(o -> !o.getId().equals(w.getId()))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("FACILITY_HAS_WAREHOUSE", "Facility " + facility + " is already configured as warehouse " + o.getCode());
                });
        String calendar = blankToNull(r.calendarCode());
        List<Ref> check = new ArrayList<>();
        if (!facility.equals(w.getFacilityRef())) {
            check.add(Ref.facility(facility, "facilityCode"));
        }
        if (calendar != null && !calendar.equals(w.getCalendarRef())) {
            check.add(Ref.calendar(calendar, "calendarCode"));
        }
        owners.requireActive(w.getTenantId(), check);
        w.update(facility, calendar, Rules.timeZone(r.timeZone()));
    }

    @Override
    protected void describe(Warehouse w, Map<String, Object> v) {
        v.put("facilityCode", w.getFacilityRef());
        v.put("calendarCode", w.getCalendarRef());
        v.put("timeZone", w.getTimeZone());
    }

    @Override
    public long activeDependents(Warehouse w) {
        return dependents.ofWarehouse(w);
    }
}
