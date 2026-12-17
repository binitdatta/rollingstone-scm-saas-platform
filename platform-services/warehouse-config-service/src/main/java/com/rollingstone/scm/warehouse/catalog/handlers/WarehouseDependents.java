package com.rollingstone.scm.warehouse.catalog.handlers;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouse.model.*;
import com.rollingstone.scm.warehouse.model.GovernedEntity.Lifecycle;

/** Counts the ACTIVE records inside a warehouse: it cannot be deactivated while any is in use. */
@Component
public class WarehouseDependents {

    private final Zone.Repository zones;
    private final DockDoor.Repository doors;
    private final YardPosition.Repository yard;
    private final Equipment.Repository equipment;
    private final WorkArea.Repository workAreas;
    private final PickPath.Repository pickPaths;
    private final StorageCompatibility.Repository compatibility;
    private final WarehouseStrategy.Repository strategies;
    private final WaveTemplate.Repository waves;
    private final LabelTemplate.Repository labels;

    public WarehouseDependents(Zone.Repository zones, DockDoor.Repository doors, YardPosition.Repository yard, Equipment.Repository equipment,
                               WorkArea.Repository workAreas, PickPath.Repository pickPaths, StorageCompatibility.Repository compatibility,
                               WarehouseStrategy.Repository strategies, WaveTemplate.Repository waves, LabelTemplate.Repository labels) {
        this.zones = zones;
        this.doors = doors;
        this.yard = yard;
        this.equipment = equipment;
        this.workAreas = workAreas;
        this.pickPaths = pickPaths;
        this.compatibility = compatibility;
        this.strategies = strategies;
        this.waves = waves;
        this.labels = labels;
    }

    public long ofWarehouse(Warehouse w) {
        String t = w.getTenantId();
        Long id = w.getId();
        Lifecycle a = Lifecycle.ACTIVE;
        return zones.countByTenantIdAndWarehouseIdAndLifecycleStatus(t, id, a)
                + doors.countByTenantIdAndWarehouseIdAndLifecycleStatus(t, id, a)
                + yard.countByTenantIdAndWarehouseIdAndLifecycleStatus(t, id, a)
                + equipment.countByTenantIdAndWarehouseIdAndLifecycleStatus(t, id, a)
                + workAreas.countByTenantIdAndWarehouseIdAndLifecycleStatus(t, id, a)
                + pickPaths.countByTenantIdAndWarehouseIdAndLifecycleStatus(t, id, a)
                + compatibility.countByTenantIdAndWarehouseIdAndLifecycleStatus(t, id, a)
                + strategies.countByTenantIdAndWarehouseIdAndLifecycleStatus(t, id, a)
                + waves.countByTenantIdAndWarehouseIdAndLifecycleStatus(t, id, a)
                + labels.countByTenantIdAndWarehouseIdAndLifecycleStatus(t, id, a);
    }
}
