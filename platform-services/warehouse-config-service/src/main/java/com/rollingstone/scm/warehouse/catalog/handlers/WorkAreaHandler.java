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

/** A task assignment boundary for one kind of operation. Packing stations only belong to PACKING work areas. */
@Component
public class WorkAreaHandler extends DetailHandler<WorkArea, Requests.WorkAreaRequest> {

    private final WorkArea.Repository repository;
    private final WorkAreaZone.Repository workAreaZones;
    private final PackingStation.Repository stations;
    private final WarehouseRefs refs;

    public WorkAreaHandler(Lookups lookups, WorkArea.Repository repository, WorkAreaZone.Repository workAreaZones, PackingStation.Repository stations,
                           WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.workAreaZones = workAreaZones;
        this.stations = stations;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.WORK_AREA; }
    @Override public Class<Requests.WorkAreaRequest> requestType() { return Requests.WorkAreaRequest.class; }
    @Override public WorkArea.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the warehouse, e.g. PICK-AMB").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.options("operationType", "Operation", Rules.OPERATION_TYPES, null).locked());
    }

    @Override
    public WorkArea create(String tenantId, Requests.WorkAreaRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        repository.findByTenantIdAndWarehouseIdAndCode(tenantId, w.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("WORK_AREA_EXISTS", "Warehouse " + w.getCode() + " already has a work area " + r.code());
        });
        WorkArea a = new WorkArea(tenantId, w.getId(), r.code());
        a.update(r.name().trim(), Rules.oneOf(r.operationType(), Rules.OPERATION_TYPES, "operationType"));
        return a;
    }

    @Override
    public void apply(WorkArea a, Requests.WorkAreaRequest r) {
        WarehouseRefs.unchanged(refs.warehouseCode(a.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "work area");
        WarehouseRefs.unchanged(a.getCode(), r.code(), "code", "work area");
        String operation = Rules.oneOf(r.operationType(), Rules.OPERATION_TYPES, "operationType");
        if (!"PACKING".equals(operation) && stations.findByTenantIdAndWorkAreaId(a.getTenantId(), a.getId()).stream().anyMatch(Rules::live)) {
            throw new ApiException.BusinessRule("WORK_AREA_HAS_STATIONS", "Work area " + a.getCode() + " has packing stations: it stays a PACKING area");
        }
        a.update(r.name().trim(), operation);
    }

    @Override
    protected void describe(WorkArea a, Map<String, Object> v) {
        v.put("warehouseCode", refs.warehouseCode(a.getWarehouseId()));
        v.put("code", a.getCode());
        v.put("name", a.getName());
        v.put("operationType", a.getOperationType());
    }

    @Override
    public List<GovernedEntity> parents(WorkArea a) {
        return List.of(refs.warehouseById(a.getWarehouseId()));
    }

    @Override
    public long activeDependents(WorkArea a) {
        return workAreaZones.countByTenantIdAndWorkAreaIdAndLifecycleStatus(a.getTenantId(), a.getId(), Lifecycle.ACTIVE)
                + stations.countByTenantIdAndWorkAreaIdAndLifecycleStatus(a.getTenantId(), a.getId(), Lifecycle.ACTIVE);
    }

    @Override
    public String summary(WorkArea a) {
        return refs.warehouseCode(a.getWarehouseId()) + "/" + a.getCode() + " - " + a.getName() + " (" + a.getOperationType() + ")";
    }
}
