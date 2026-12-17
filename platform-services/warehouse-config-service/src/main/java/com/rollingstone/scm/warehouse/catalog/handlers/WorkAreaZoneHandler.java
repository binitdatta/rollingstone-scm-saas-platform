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
 * A zone in a work area. Assignment boundaries do not overlap: a zone belongs to at most one live work area per kind
 * of operation (it may be in a PICKING and a COUNTING area, not in two PICKING areas). To move a zone, archive the
 * membership and create a new one.
 */
@Component
public class WorkAreaZoneHandler extends DetailHandler<WorkAreaZone, Requests.WorkAreaZoneRequest> {

    private final WorkAreaZone.Repository repository;
    private final WorkArea.Repository workAreas;
    private final WarehouseRefs refs;

    public WorkAreaZoneHandler(Lookups lookups, WorkAreaZone.Repository repository, WorkArea.Repository workAreas, WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.workAreas = workAreas;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.WORK_AREA_ZONE; }
    @Override public Class<Requests.WorkAreaZoneRequest> requestType() { return Requests.WorkAreaZoneRequest.class; }
    @Override public WorkAreaZone.Repository repository() { return repository; }
    @Override public boolean updatable() { return false; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("workAreaCode", "Work area", true, null).fixed(),
                FieldSpec.text("zoneCode", "Zone", true, "A zone of the same warehouse").fixed());
    }

    @Override
    public WorkAreaZone create(String tenantId, Requests.WorkAreaZoneRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        WorkArea a = refs.workArea(w, r.workAreaCode());
        Zone z = refs.zone(w, r.zoneCode(), "zoneCode");
        repository.findByTenantIdAndWorkAreaIdAndZoneId(tenantId, a.getId(), z.getId()).ifPresent(o -> {
            throw new ApiException.Conflict("ZONE_ALREADY_IN_WORK_AREA", "Zone " + z.getCode() + " is already in work area " + a.getCode() + " (#" + o.getId() + ")");
        });
        for (WorkArea other : workAreas.findByTenantIdAndWarehouseIdOrderByCode(tenantId, w.getId())) {
            if (other.getId().equals(a.getId()) || !other.getOperationType().equals(a.getOperationType()) || !Rules.live(other)) {
                continue;
            }
            repository.findByTenantIdAndWorkAreaIdAndZoneId(tenantId, other.getId(), z.getId()).filter(Rules::live).ifPresent(o -> {
                throw new ApiException.BusinessRule("ZONE_ALREADY_COVERED", "Zone " + z.getCode() + " is already in " + other.getOperationType()
                        + " work area " + other.getCode() + ": one team per zone and operation");
            });
        }
        return new WorkAreaZone(tenantId, a.getId(), z.getId());
    }

    @Override
    public void apply(WorkAreaZone m, Requests.WorkAreaZoneRequest r) {
        throw new ApiException.BusinessRule("NOT_UPDATABLE", "A work area zone has nothing to edit: archive it and add the zone again");
    }

    @Override
    protected void describe(WorkAreaZone m, Map<String, Object> v) {
        WorkArea a = refs.workAreaById(m.getWorkAreaId());
        v.put("warehouseCode", refs.warehouseCode(a.getWarehouseId()));
        v.put("workAreaCode", a.getCode());
        v.put("operationType", a.getOperationType());
        v.put("zoneCode", refs.zoneById(m.getZoneId()).getCode());
    }

    @Override
    public List<GovernedEntity> parents(WorkAreaZone m) {
        return List.of(refs.workAreaById(m.getWorkAreaId()), refs.zoneById(m.getZoneId()));
    }

    @Override
    public String summary(WorkAreaZone m) {
        return refs.workAreaById(m.getWorkAreaId()).getCode() + " covers zone " + refs.zoneById(m.getZoneId()).getCode();
    }
}
