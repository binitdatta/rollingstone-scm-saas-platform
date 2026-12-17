package com.rollingstone.scm.warehouse.catalog.handlers;

import java.util.Locale;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouse.catalog.Lookups;
import com.rollingstone.scm.warehouse.catalog.MasterType;
import com.rollingstone.scm.warehouse.common.error.ApiException;
import com.rollingstone.scm.warehouse.model.Aisle;
import com.rollingstone.scm.warehouse.model.GovernedEntity;
import com.rollingstone.scm.warehouse.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.warehouse.model.Location;
import com.rollingstone.scm.warehouse.model.PickPath;
import com.rollingstone.scm.warehouse.model.Rack;
import com.rollingstone.scm.warehouse.model.Warehouse;
import com.rollingstone.scm.warehouse.model.WorkArea;
import com.rollingstone.scm.warehouse.model.Zone;

/**
 * Resolves the business keys requests use into records: a warehouse by code; a zone, work area or pick path by its
 * code in that warehouse; an aisle by code in its zone, a rack in its aisle, a location by code in its zone. Codes are
 * unique only within their parent, so the same zone code may exist in two warehouses.
 */
@Component
public class WarehouseRefs {

    private final Lookups lookups;
    private final Warehouse.Repository warehouses;
    private final Zone.Repository zones;
    private final Aisle.Repository aisles;
    private final Rack.Repository racks;
    private final Location.Repository locations;
    private final WorkArea.Repository workAreas;
    private final PickPath.Repository pickPaths;

    public WarehouseRefs(Lookups lookups, Warehouse.Repository warehouses, Zone.Repository zones, Aisle.Repository aisles, Rack.Repository racks,
                         Location.Repository locations, WorkArea.Repository workAreas, PickPath.Repository pickPaths) {
        this.lookups = lookups;
        this.warehouses = warehouses;
        this.zones = zones;
        this.aisles = aisles;
        this.racks = racks;
        this.locations = locations;
        this.workAreas = workAreas;
        this.pickPaths = pickPaths;
    }

    public Warehouse warehouse(String tenantId, String code) {
        return lookups.require(warehouses, tenantId, code, MasterType.WAREHOUSE, "warehouseCode");
    }

    public Zone zone(Warehouse w, String zoneCode, String field) {
        String code = norm(zoneCode);
        Zone z = zones.findByTenantIdAndWarehouseIdAndCode(w.getTenantId(), w.getId(), code)
                .orElseThrow(() -> unknown(field, "warehouse " + w.getCode() + " has no zone '" + code + "'"));
        return usable(z, field, "zone " + w.getCode() + "/" + code);
    }

    public Aisle aisle(Warehouse w, Zone z, String aisleCode) {
        String code = norm(aisleCode);
        Aisle a = aisles.findByTenantIdAndZoneIdAndCode(z.getTenantId(), z.getId(), code)
                .orElseThrow(() -> unknown("aisleCode", "zone " + w.getCode() + "/" + z.getCode() + " has no aisle '" + code + "'"));
        return usable(a, "aisleCode", "aisle " + z.getCode() + "/" + code);
    }

    public Rack rack(Aisle a, String rackCode) {
        String code = norm(rackCode);
        Rack r = racks.findByTenantIdAndAisleIdAndCode(a.getTenantId(), a.getId(), code)
                .orElseThrow(() -> unknown("rackCode", "aisle " + a.getCode() + " has no rack '" + code + "'"));
        return usable(r, "rackCode", "rack " + a.getCode() + "/" + code);
    }

    public Location location(Warehouse w, Zone z, String locationCode) {
        String code = norm(locationCode);
        Location l = locations.findByTenantIdAndZoneIdAndCode(z.getTenantId(), z.getId(), code)
                .orElseThrow(() -> unknown("locationCode", "zone " + w.getCode() + "/" + z.getCode() + " has no location '" + code + "'"));
        return usable(l, "locationCode", "location " + z.getCode() + "/" + code);
    }

    public WorkArea workArea(Warehouse w, String workAreaCode) {
        String code = norm(workAreaCode);
        WorkArea a = workAreas.findByTenantIdAndWarehouseIdAndCode(w.getTenantId(), w.getId(), code)
                .orElseThrow(() -> unknown("workAreaCode", "warehouse " + w.getCode() + " has no work area '" + code + "'"));
        return usable(a, "workAreaCode", "work area " + w.getCode() + "/" + code);
    }

    public PickPath pickPath(Warehouse w, String pickPathCode) {
        String code = norm(pickPathCode);
        PickPath p = pickPaths.findByTenantIdAndWarehouseIdAndCode(w.getTenantId(), w.getId(), code)
                .orElseThrow(() -> unknown("pickPathCode", "warehouse " + w.getCode() + " has no pick path '" + code + "'"));
        return usable(p, "pickPathCode", "pick path " + w.getCode() + "/" + code);
    }

    public Warehouse warehouseById(Long id) { return warehouses.findById(id).orElseThrow(); }
    public Zone zoneById(Long id) { return zones.findById(id).orElseThrow(); }
    public Aisle aisleById(Long id) { return aisles.findById(id).orElseThrow(); }
    public Rack rackById(Long id) { return racks.findById(id).orElseThrow(); }
    public Location locationById(Long id) { return locations.findById(id).orElseThrow(); }
    public WorkArea workAreaById(Long id) { return workAreas.findById(id).orElseThrow(); }
    public PickPath pickPathById(Long id) { return pickPaths.findById(id).orElseThrow(); }

    public String warehouseCode(Long warehouseId) {
        return warehouses.findById(warehouseId).map(Warehouse::getCode).orElse("#" + warehouseId);
    }

    /** The warehouse a zone belongs to. */
    public Warehouse warehouseOfZone(Long zoneId) {
        return warehouseById(zoneById(zoneId).getWarehouseId());
    }

    /** The aisle and rack a location hangs off, when it has a rack: rack -> aisle. */
    public Optional<Aisle> aisleOfRack(Long rackId) {
        return rackId == null ? Optional.empty() : Optional.of(aisleById(rackById(rackId).getAisleId()));
    }

    /** WH/ZONE/LOCATION: how people name a location across warehouses. */
    public String locationAddress(Location l) {
        Zone z = zoneById(l.getZoneId());
        return warehouseCode(z.getWarehouseId()) + "/" + z.getCode() + "/" + l.getCode();
    }

    public static String norm(String code) {
        return code == null ? null : code.trim().toUpperCase(Locale.ROOT);
    }

    private static <T extends GovernedEntity> T usable(T e, String field, String what) {
        if (e.getLifecycleStatus() == Lifecycle.ARCHIVED) {
            throw new ApiException.BusinessRule("REFERENCE_ARCHIVED", field + ": " + what + " is archived");
        }
        return e;
    }

    static ApiException unknown(String field, String why) {
        return new ApiException.BusinessRule("UNKNOWN_REFERENCE", field + ": " + why);
    }

    /** 422 when a field that identifies the record is sent with another value on update. */
    static void unchanged(Object before, Object now, String field, String what) {
        if (before != null && !before.equals(now)) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", field + " of a " + what + " can never change (was " + before + ", got " + now
                    + "): archive it and create a new one");
        }
    }
}
