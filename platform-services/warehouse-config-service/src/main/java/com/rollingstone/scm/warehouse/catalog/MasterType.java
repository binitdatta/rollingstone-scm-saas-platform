package com.rollingstone.scm.warehouse.catalog;

import java.util.Arrays;
import java.util.Optional;

/**
 * The warehouse configuration types this service owns. {@code path} is the REST collection (/api/v1/{path}),
 * {@code aggregate} the event aggregate type (ZoneApproved, ...). Coded types (warehouses and the three catalogs) are
 * addressed by a tenant-wide code; everything inside a warehouse by numeric id, its code being unique only within
 * its parent (zone A1 may exist in two warehouses).
 */
public enum MasterType {

    WAREHOUSE("warehouses", "Warehouse", "Warehouses", "Site & layout", "bi-building", true),
    ZONE_TYPE("zone-types", "ZoneType", "Zone types", "Site & layout", "bi-tags", true),
    ZONE("zones", "Zone", "Zones", "Site & layout", "bi-bounding-box", false),
    AISLE("aisles", "Aisle", "Aisles", "Site & layout", "bi-distribute-horizontal", false),
    RACK("racks", "Rack", "Racks", "Site & layout", "bi-bookshelf", false),
    LOCATION_TYPE("location-types", "LocationType", "Location types", "Locations", "bi-tags", true),
    LOCATION("locations", "Location", "Locations", "Locations", "bi-geo", false),
    LOCATION_CAPACITY("location-capacities", "LocationCapacity", "Location capacity", "Locations", "bi-box", false),
    STORAGE_COMPATIBILITY("storage-compatibilities", "StorageCompatibility", "Storage compatibility", "Locations", "bi-shield-check", false),
    DOCK_DOOR("dock-doors", "DockDoor", "Dock doors", "Dock & yard", "bi-door-open", false),
    YARD_POSITION("yard-positions", "YardPosition", "Yard positions", "Dock & yard", "bi-p-square", false),
    EQUIPMENT_TYPE("equipment-types", "EquipmentType", "Equipment types", "Equipment & work areas", "bi-tags", true),
    EQUIPMENT("equipment", "Equipment", "Equipment", "Equipment & work areas", "bi-truck-flatbed", false),
    WORK_AREA("work-areas", "WorkArea", "Work areas", "Equipment & work areas", "bi-people", false),
    WORK_AREA_ZONE("work-area-zones", "WorkAreaZone", "Work area zones", "Equipment & work areas", "bi-diagram-3", false),
    PACKING_STATION("packing-stations", "PackingStation", "Packing stations", "Equipment & work areas", "bi-box-seam", false),
    PICK_PATH("pick-paths", "PickPath", "Pick paths", "Operating rules", "bi-signpost-split", false),
    PICK_PATH_STEP("pick-path-steps", "PickPathStep", "Pick path steps", "Operating rules", "bi-list-ol", false),
    WAREHOUSE_STRATEGY("warehouse-strategies", "WarehouseStrategy", "Strategies", "Operating rules", "bi-sliders", false),
    WAVE_TEMPLATE("wave-templates", "WaveTemplate", "Wave templates", "Operating rules", "bi-water", false),
    LABEL_TEMPLATE("label-templates", "LabelTemplate", "Label templates", "Operating rules", "bi-upc", false);

    private final String path;
    private final String aggregate;
    private final String label;
    private final String group;
    private final String icon;
    private final boolean coded;

    MasterType(String path, String aggregate, String label, String group, String icon, boolean coded) {
        this.path = path;
        this.aggregate = aggregate;
        this.label = label;
        this.group = group;
        this.icon = icon;
        this.coded = coded;
    }

    public String path() { return path; }
    public String aggregate() { return aggregate; }
    public String label() { return label; }
    public String group() { return group; }
    public String icon() { return icon; }
    public boolean coded() { return coded; }

    /**
     * Types the platform template holds (pseudo-tenant PLATFORM) and copies into every new tenant: the zone, location
     * and equipment type catalogs. A tenant's warehouses and everything in them never live in the template.
     */
    public boolean templated() {
        return this == ZONE_TYPE || this == LOCATION_TYPE || this == EQUIPMENT_TYPE;
    }

    public static Optional<MasterType> byPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
