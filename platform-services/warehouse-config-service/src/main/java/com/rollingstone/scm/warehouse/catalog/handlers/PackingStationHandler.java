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

/** A packing station. It belongs to a work area whose operation is PACKING. */
@Component
public class PackingStationHandler extends DetailHandler<PackingStation, Requests.PackingStationRequest> {

    private final PackingStation.Repository repository;
    private final WarehouseRefs refs;

    public PackingStationHandler(Lookups lookups, PackingStation.Repository repository, WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.PACKING_STATION; }
    @Override public Class<Requests.PackingStationRequest> requestType() { return Requests.PackingStationRequest.class; }
    @Override public PackingStation.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("workAreaCode", "Work area", true, "A PACKING work area").fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the work area, e.g. PK-07").fixed(),
                FieldSpec.options("stationType", "Station type", Rules.STATION_TYPES, null),
                FieldSpec.decimal("maxWeightKg", "Scale limit (kg)", false, null));
    }

    @Override
    public PackingStation create(String tenantId, Requests.PackingStationRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        WorkArea a = refs.workArea(w, r.workAreaCode());
        if (!"PACKING".equals(a.getOperationType())) {
            throw new ApiException.BusinessRule("WORK_AREA_NOT_PACKING", "Work area " + a.getCode() + " is a " + a.getOperationType()
                    + " area; packing stations belong to a PACKING work area");
        }
        repository.findByTenantIdAndWorkAreaIdAndCode(tenantId, a.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("PACKING_STATION_EXISTS", "Work area " + a.getCode() + " already has a station " + r.code());
        });
        PackingStation s = new PackingStation(tenantId, a.getId(), r.code());
        s.update(Rules.oneOf(r.stationType(), Rules.STATION_TYPES, "stationType"), Rules.positive(r.maxWeightKg(), "maxWeightKg"));
        return s;
    }

    @Override
    public void apply(PackingStation s, Requests.PackingStationRequest r) {
        WorkArea a = refs.workAreaById(s.getWorkAreaId());
        WarehouseRefs.unchanged(refs.warehouseCode(a.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "packing station");
        WarehouseRefs.unchanged(a.getCode(), WarehouseRefs.norm(r.workAreaCode()), "workAreaCode", "packing station");
        WarehouseRefs.unchanged(s.getCode(), r.code(), "code", "packing station");
        s.update(Rules.oneOf(r.stationType(), Rules.STATION_TYPES, "stationType"), Rules.positive(r.maxWeightKg(), "maxWeightKg"));
    }

    @Override
    protected void describe(PackingStation s, Map<String, Object> v) {
        WorkArea a = refs.workAreaById(s.getWorkAreaId());
        v.put("warehouseCode", refs.warehouseCode(a.getWarehouseId()));
        v.put("workAreaCode", a.getCode());
        v.put("code", s.getCode());
        v.put("stationType", s.getStationType());
        v.put("maxWeightKg", Rules.num(s.getMaxWeightKg()));
    }

    @Override
    public List<GovernedEntity> parents(PackingStation s) {
        return List.of(refs.workAreaById(s.getWorkAreaId()));
    }

    @Override
    public String summary(PackingStation s) {
        return refs.workAreaById(s.getWorkAreaId()).getCode() + " station " + s.getCode() + " (" + s.getStationType() + ")";
    }
}
