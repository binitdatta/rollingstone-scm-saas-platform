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
 * Kinds of location and what may happen in them. A location that may hold several items necessarily holds several
 * lots too: mixedItemAllowed without mixedLotAllowed is refused. A quarantine type is neither pickable nor reservable.
 */
@Component
public class LocationTypeHandler extends CodedHandler<LocationType, Requests.LocationTypeRequest> {

    private final LocationType.Repository repository;
    private final Location.Repository locations;

    public LocationTypeHandler(Lookups lookups, LocationType.Repository repository, Location.Repository locations) {
        super(lookups);
        this.repository = repository;
        this.locations = locations;
    }

    @Override public MasterType type() { return MasterType.LOCATION_TYPE; }
    @Override public Class<Requests.LocationTypeRequest> requestType() { return Requests.LocationTypeRequest.class; }
    @Override public LocationType.Repository repository() { return repository; }
    @Override protected LocationType newEntity(String tenantId, String code) { return new LocationType(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.bool("pickable", "Pickable", "Orders may be picked from it").locked(),
                FieldSpec.bool("reservable", "Reservable", "Its stock may be allocated to orders").locked(),
                FieldSpec.bool("mixedItemAllowed", "Mixed items", "May hold more than one item"),
                FieldSpec.bool("mixedLotAllowed", "Mixed lots", "May hold more than one lot of an item"));
    }

    @Override
    protected void applyFields(LocationType t, Requests.LocationTypeRequest r) {
        boolean mixedItem = Boolean.TRUE.equals(r.mixedItemAllowed());
        boolean mixedLot = Boolean.TRUE.equals(r.mixedLotAllowed());
        if (mixedItem && !mixedLot) {
            throw new ApiException.BusinessRule("MIXED_ITEM_NEEDS_MIXED_LOT",
                    "A location type that may hold several items holds several lots as well: set mixedLotAllowed too");
        }
        t.update(Boolean.TRUE.equals(r.pickable()), r.reservable() == null || r.reservable(), mixedItem, mixedLot);
    }

    @Override
    protected void describe(LocationType t, Map<String, Object> v) {
        v.put("pickable", t.isPickable());
        v.put("reservable", t.isReservable());
        v.put("mixedItemAllowed", t.isMixedItemAllowed());
        v.put("mixedLotAllowed", t.isMixedLotAllowed());
    }

    @Override
    public long activeDependents(LocationType t) {
        return locations.countByTenantIdAndLocationTypeIdAndLifecycleStatus(t.getTenantId(), t.getId(), Lifecycle.ACTIVE);
    }
}
