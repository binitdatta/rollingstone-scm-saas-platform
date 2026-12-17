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
 * A storage location. Its barcode is what scanners read: unique in the tenant, by default WAREHOUSE-ZONE-CODE. A
 * location in a rack names both the aisle and the rack (the rack must be in that aisle of the same zone). The
 * operational state (OPEN, BLOCKED, MAINTENANCE) may change while the location is ACTIVE; type, rack and barcode may not.
 */
@Component
public class LocationHandler extends DetailHandler<Location, Requests.LocationRequest> {

    private final Location.Repository repository;
    private final LocationType.Repository locationTypes;
    private final LocationCapacity.Repository capacities;
    private final PickPathStep.Repository steps;
    private final WarehouseRefs refs;

    public LocationHandler(Lookups lookups, Location.Repository repository, LocationType.Repository locationTypes,
                           LocationCapacity.Repository capacities, PickPathStep.Repository steps, WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.locationTypes = locationTypes;
        this.capacities = capacities;
        this.steps = steps;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.LOCATION; }
    @Override public Class<Requests.LocationRequest> requestType() { return Requests.LocationRequest.class; }
    @Override public Location.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("zoneCode", "Zone", true, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the zone, e.g. A01-03-B-02").fixed(),
                FieldSpec.ref("locationTypeCode", "Location type", MasterType.LOCATION_TYPE, null).locked(),
                FieldSpec.text("aisleCode", "Aisle", false, "With a rack: the aisle the rack stands in").locked(),
                FieldSpec.text("rackCode", "Rack", false, "Empty for floor, staging and dock locations").locked(),
                FieldSpec.text("bay", "Bay", false, null),
                FieldSpec.text("level", "Level", false, null),
                FieldSpec.text("position", "Position", false, null),
                FieldSpec.text("barcode", "Barcode", false, "Empty = WAREHOUSE-ZONE-CODE. Unique in the tenant.").locked(),
                FieldSpec.number("pickSequence", "Pick sequence", false, "Walk order within the zone (default 0)"),
                FieldSpec.options("operationalState", "Operational state", List.of("OPEN", "BLOCKED", "MAINTENANCE"),
                        "Day-to-day state; BLOCKED and MAINTENANCE locations take no putaway or picks").optional());
    }

    @Override
    public Location create(String tenantId, Requests.LocationRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        Zone z = refs.zone(w, r.zoneCode(), "zoneCode");
        repository.findByTenantIdAndZoneIdAndCode(tenantId, z.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("LOCATION_EXISTS", "Zone " + w.getCode() + "/" + z.getCode() + " already has a location " + r.code());
        });
        Location l = new Location(tenantId, z.getId(), r.code());
        fill(l, w, z, r);
        return l;
    }

    @Override
    public void apply(Location l, Requests.LocationRequest r) {
        Zone z = refs.zoneById(l.getZoneId());
        Warehouse w = refs.warehouseById(z.getWarehouseId());
        WarehouseRefs.unchanged(w.getCode(), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "location");
        WarehouseRefs.unchanged(z.getCode(), WarehouseRefs.norm(r.zoneCode()), "zoneCode", "location");
        WarehouseRefs.unchanged(l.getCode(), r.code(), "code", "location");
        fill(l, w, z, r);
    }

    private void fill(Location l, Warehouse w, Zone z, Requests.LocationRequest r) {
        LocationType t = lookups.require(locationTypes, l.getTenantId(), r.locationTypeCode(), MasterType.LOCATION_TYPE, "locationTypeCode");
        String aisleCode = blankToNull(r.aisleCode());
        String rackCode = blankToNull(r.rackCode());
        if ((aisleCode == null) != (rackCode == null)) {
            throw new ApiException.BusinessRule("RACK_INCOMPLETE", "A location in a rack names both aisleCode and rackCode; a floor location names neither");
        }
        Rack rack = rackCode == null ? null : refs.rack(refs.aisle(w, z, aisleCode), rackCode);
        String barcode = blankToNull(r.barcode());
        if (barcode == null) {
            barcode = w.getCode() + "-" + z.getCode() + "-" + l.getCode();
            if (barcode.length() > 128) {
                throw new ApiException.BusinessRule("BARCODE_REQUIRED", "The default barcode would exceed 128 characters: send a barcode");
            }
        }
        String code = barcode;
        repository.findByTenantIdAndBarcode(l.getTenantId(), barcode)
                .filter(o -> !o.getId().equals(l.getId()))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("DUPLICATE_BARCODE", "Barcode " + code + " is already used by location " + refs.locationAddress(o));
                });
        Location.OperationalState state = r.operationalState() == null || r.operationalState().isBlank() ? Location.OperationalState.OPEN
                : Rules.oneOf(r.operationalState(), Location.OperationalState.class, "operationalState");
        l.update(rack == null ? null : rack.getId(), t.getId(), blankToNull(r.bay()), blankToNull(r.level()), blankToNull(r.position()), barcode,
                r.pickSequence() == null ? 0 : r.pickSequence(), state);
    }

    @Override
    protected void describe(Location l, Map<String, Object> v) {
        Zone z = refs.zoneById(l.getZoneId());
        v.put("warehouseCode", refs.warehouseCode(z.getWarehouseId()));
        v.put("zoneCode", z.getCode());
        v.put("code", l.getCode());
        v.put("locationTypeCode", lookups.code(locationTypes, l.getLocationTypeId()));
        v.put("aisleCode", refs.aisleOfRack(l.getRackId()).map(Aisle::getCode).orElse(null));
        v.put("rackCode", l.getRackId() == null ? null : refs.rackById(l.getRackId()).getCode());
        v.put("bay", l.getBay());
        v.put("level", l.getLevelCode());
        v.put("position", l.getPositionCode());
        v.put("barcode", l.getBarcode());
        v.put("pickSequence", l.getPickSequence());
        v.put("operationalState", l.getOperationalState().name());
    }

    @Override
    public org.springframework.data.domain.Page<Location> search(String tenantId, Lifecycle status, String q, org.springframework.data.domain.Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(java.util.Locale.ROOT) + "%";
        return repository.search(tenantId, status, like, org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                org.springframework.data.domain.Sort.by("zoneId", "pickSequence", "code")));
    }

    @Override
    public List<GovernedEntity> parents(Location l) {
        List<GovernedEntity> p = new ArrayList<>();
        p.add(refs.zoneById(l.getZoneId()));
        p.add(locationTypes.findById(l.getLocationTypeId()).orElseThrow());
        if (l.getRackId() != null) {
            p.add(refs.rackById(l.getRackId()));
        }
        return p;
    }

    @Override
    public long activeDependents(Location l) {
        return capacities.countByTenantIdAndLocationIdAndLifecycleStatus(l.getTenantId(), l.getId(), Lifecycle.ACTIVE)
                + steps.countByTenantIdAndLocationIdAndLifecycleStatus(l.getTenantId(), l.getId(), Lifecycle.ACTIVE);
    }

    @Override
    public String summary(Location l) {
        return refs.locationAddress(l) + " [" + l.getBarcode() + "]";
    }
}
