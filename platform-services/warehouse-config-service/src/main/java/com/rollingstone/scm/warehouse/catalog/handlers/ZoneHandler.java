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
 * An area of a warehouse with one purpose, given by its zone type (receiving, reserve, forward pick, staging ...). A
 * temperature profile (item-service: AMBIENT, CHILLED, FROZEN ...) says which goods it can keep.
 */
@Component
public class ZoneHandler extends DetailHandler<Zone, Requests.ZoneRequest> {

    private final Zone.Repository repository;
    private final ZoneType.Repository zoneTypes;
    private final Aisle.Repository aisles;
    private final Location.Repository locations;
    private final WorkAreaZone.Repository workAreaZones;
    private final DockDoor.Repository doors;
    private final WarehouseRefs refs;
    private final OwnerServices owners;

    public ZoneHandler(Lookups lookups, Zone.Repository repository, ZoneType.Repository zoneTypes, Aisle.Repository aisles,
                       Location.Repository locations, WorkAreaZone.Repository workAreaZones, DockDoor.Repository doors, WarehouseRefs refs,
                       OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.zoneTypes = zoneTypes;
        this.aisles = aisles;
        this.locations = locations;
        this.workAreaZones = workAreaZones;
        this.doors = doors;
        this.refs = refs;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.ZONE; }
    @Override public Class<Requests.ZoneRequest> requestType() { return Requests.ZoneRequest.class; }
    @Override public Zone.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the warehouse, e.g. RES-A").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.ref("zoneTypeCode", "Zone type", MasterType.ZONE_TYPE, null).locked(),
                FieldSpec.text("temperatureProfileCode", "Temperature profile", false, "From item data: AMBIENT, CHILLED, FROZEN ...").locked());
    }

    @Override
    public Zone create(String tenantId, Requests.ZoneRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        repository.findByTenantIdAndWarehouseIdAndCode(tenantId, w.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("ZONE_EXISTS", "Warehouse " + w.getCode() + " already has a zone " + r.code() + " (#" + o.getId() + ")");
        });
        Zone z = new Zone(tenantId, w.getId(), r.code());
        fill(z, r);
        return z;
    }

    @Override
    public void apply(Zone z, Requests.ZoneRequest r) {
        WarehouseRefs.unchanged(refs.warehouseCode(z.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "zone");
        WarehouseRefs.unchanged(z.getCode(), r.code(), "code", "zone");
        fill(z, r);
    }

    private void fill(Zone z, Requests.ZoneRequest r) {
        ZoneType t = lookups.require(zoneTypes, z.getTenantId(), r.zoneTypeCode(), MasterType.ZONE_TYPE, "zoneTypeCode");
        String temperature = blankToNull(r.temperatureProfileCode());
        if (temperature != null && !temperature.equals(z.getTemperatureProfileRef())) {
            owners.requireActive(z.getTenantId(), List.of(Ref.temperatureProfile(temperature, "temperatureProfileCode")));
        }
        z.update(t.getId(), r.name().trim(), temperature);
    }

    @Override
    protected void describe(Zone z, Map<String, Object> v) {
        v.put("warehouseCode", refs.warehouseCode(z.getWarehouseId()));
        v.put("code", z.getCode());
        v.put("name", z.getName());
        v.put("zoneTypeCode", lookups.code(zoneTypes, z.getZoneTypeId()));
        v.put("temperatureProfileCode", z.getTemperatureProfileRef());
    }

    @Override
    public List<GovernedEntity> parents(Zone z) {
        return List.of(refs.warehouseById(z.getWarehouseId()), zoneTypes.findById(z.getZoneTypeId()).orElseThrow());
    }

    @Override
    public long activeDependents(Zone z) {
        String t = z.getTenantId();
        return aisles.countByTenantIdAndZoneIdAndLifecycleStatus(t, z.getId(), Lifecycle.ACTIVE)
                + locations.countByTenantIdAndZoneIdAndLifecycleStatus(t, z.getId(), Lifecycle.ACTIVE)
                + workAreaZones.countByTenantIdAndZoneIdAndLifecycleStatus(t, z.getId(), Lifecycle.ACTIVE)
                + doors.countByTenantIdAndStagingZoneIdAndLifecycleStatus(t, z.getId(), Lifecycle.ACTIVE);
    }

    @Override
    public String summary(Zone z) {
        return refs.warehouseCode(z.getWarehouseId()) + "/" + z.getCode() + " - " + z.getName();
    }
}
