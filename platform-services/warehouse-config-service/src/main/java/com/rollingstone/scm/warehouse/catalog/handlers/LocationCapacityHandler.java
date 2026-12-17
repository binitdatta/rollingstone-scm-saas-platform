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
 * What fits in a location. At least one limit (weight, volume or pallets) is given and every value is positive. The
 * inside dimensions are given all three or not at all, and the volume limit can never exceed the box they describe.
 */
@Component
public class LocationCapacityHandler extends DetailHandler<LocationCapacity, Requests.LocationCapacityRequest> {

    private final LocationCapacity.Repository repository;
    private final WarehouseRefs refs;

    public LocationCapacityHandler(Lookups lookups, LocationCapacity.Repository repository, WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.LOCATION_CAPACITY; }
    @Override public Class<Requests.LocationCapacityRequest> requestType() { return Requests.LocationCapacityRequest.class; }
    @Override public LocationCapacity.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("zoneCode", "Zone", true, null).fixed(),
                FieldSpec.text("locationCode", "Location", true, null).fixed(),
                FieldSpec.decimal("maxWeightKg", "Max weight (kg)", false, null),
                FieldSpec.decimal("maxVolumeM3", "Max volume (m³)", false, null),
                FieldSpec.number("maxPallets", "Pallet positions", false, null),
                FieldSpec.decimal("lengthMm", "Inside length (mm)", false, null),
                FieldSpec.decimal("widthMm", "Inside width (mm)", false, null),
                FieldSpec.decimal("heightMm", "Inside height (mm)", false, null));
    }

    @Override
    public LocationCapacity create(String tenantId, Requests.LocationCapacityRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        Location l = refs.location(w, refs.zone(w, r.zoneCode(), "zoneCode"), r.locationCode());
        repository.findByTenantIdAndLocationId(tenantId, l.getId()).ifPresent(o -> {
            throw new ApiException.Conflict("CAPACITY_EXISTS", "Location " + refs.locationAddress(l) + " already has a capacity record (#" + o.getId()
                    + "): edit that one");
        });
        LocationCapacity c = new LocationCapacity(tenantId, l.getId());
        fill(c, r);
        return c;
    }

    @Override
    public void apply(LocationCapacity c, Requests.LocationCapacityRequest r) {
        Location l = refs.locationById(c.getLocationId());
        Zone z = refs.zoneById(l.getZoneId());
        WarehouseRefs.unchanged(refs.warehouseCode(z.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "location capacity");
        WarehouseRefs.unchanged(z.getCode(), WarehouseRefs.norm(r.zoneCode()), "zoneCode", "location capacity");
        WarehouseRefs.unchanged(l.getCode(), WarehouseRefs.norm(r.locationCode()), "locationCode", "location capacity");
        fill(c, r);
    }

    private void fill(LocationCapacity c, Requests.LocationCapacityRequest r) {
        if (r.maxWeightKg() == null && r.maxVolumeM3() == null && r.maxPallets() == null) {
            throw new ApiException.BusinessRule("CAPACITY_EMPTY", "Give at least one limit: maxWeightKg, maxVolumeM3 or maxPallets");
        }
        Rules.positive(r.maxWeightKg(), "maxWeightKg");
        Rules.positive(r.maxVolumeM3(), "maxVolumeM3");
        Rules.positive(r.maxPallets(), "maxPallets");
        Rules.positive(r.lengthMm(), "lengthMm");
        Rules.positive(r.widthMm(), "widthMm");
        Rules.positive(r.heightMm(), "heightMm");
        int dims = (r.lengthMm() == null ? 0 : 1) + (r.widthMm() == null ? 0 : 1) + (r.heightMm() == null ? 0 : 1);
        if (dims != 0 && dims != 3) {
            throw new ApiException.BusinessRule("DIMENSIONS_INCOMPLETE", "Give lengthMm, widthMm and heightMm together, or none of them");
        }
        if (dims == 3 && r.maxVolumeM3() != null) {
            BigDecimal box = Rules.cubicMetres(r.lengthMm(), r.widthMm(), r.heightMm());
            if (r.maxVolumeM3().compareTo(box) > 0) {
                throw new ApiException.BusinessRule("VOLUME_EXCEEDS_DIMENSIONS", "maxVolumeM3 " + Rules.plain(r.maxVolumeM3()) + " is more than the "
                        + Rules.plain(box) + " m³ that " + Rules.plain(r.lengthMm()) + " x " + Rules.plain(r.widthMm()) + " x "
                        + Rules.plain(r.heightMm()) + " mm can hold");
            }
        }
        c.update(r.maxWeightKg(), r.maxVolumeM3(), r.maxPallets(), r.lengthMm(), r.widthMm(), r.heightMm());
    }

    @Override
    protected void describe(LocationCapacity c, Map<String, Object> v) {
        Location l = refs.locationById(c.getLocationId());
        Zone z = refs.zoneById(l.getZoneId());
        v.put("warehouseCode", refs.warehouseCode(z.getWarehouseId()));
        v.put("zoneCode", z.getCode());
        v.put("locationCode", l.getCode());
        v.put("maxWeightKg", Rules.num(c.getMaxWeightKg()));
        v.put("maxVolumeM3", Rules.num(c.getMaxVolumeM3()));
        v.put("maxPallets", c.getMaxPallets());
        v.put("lengthMm", Rules.num(c.getLengthMm()));
        v.put("widthMm", Rules.num(c.getWidthMm()));
        v.put("heightMm", Rules.num(c.getHeightMm()));
    }

    @Override
    public List<GovernedEntity> parents(LocationCapacity c) {
        return List.of(refs.locationById(c.getLocationId()));
    }

    @Override
    public String summary(LocationCapacity c) {
        return refs.locationAddress(refs.locationById(c.getLocationId())) + " capacity";
    }
}
