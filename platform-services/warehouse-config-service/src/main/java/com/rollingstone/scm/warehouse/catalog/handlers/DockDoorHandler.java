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

/** A dock door. Its staging zone, if any, is a zone of the same warehouse. */
@Component
public class DockDoorHandler extends DetailHandler<DockDoor, Requests.DockDoorRequest> {

    private final DockDoor.Repository repository;
    private final WarehouseRefs refs;

    public DockDoorHandler(Lookups lookups, DockDoor.Repository repository, WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.DOCK_DOOR; }
    @Override public Class<Requests.DockDoorRequest> requestType() { return Requests.DockDoorRequest.class; }
    @Override public DockDoor.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the warehouse, e.g. D01").fixed(),
                FieldSpec.options("direction", "Direction", List.of("INBOUND", "OUTBOUND", "BOTH"), null),
                FieldSpec.text("stagingZoneCode", "Staging zone", false, "A zone of the same warehouse"),
                FieldSpec.decimal("maxTrailerLengthM", "Longest trailer (m)", false, "e.g. 16.15 for a 53 ft trailer"));
    }

    @Override
    public DockDoor create(String tenantId, Requests.DockDoorRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        repository.findByTenantIdAndWarehouseIdAndCode(tenantId, w.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("DOCK_DOOR_EXISTS", "Warehouse " + w.getCode() + " already has a dock door " + r.code());
        });
        DockDoor d = new DockDoor(tenantId, w.getId(), r.code());
        fill(d, w, r);
        return d;
    }

    @Override
    public void apply(DockDoor d, Requests.DockDoorRequest r) {
        Warehouse w = refs.warehouseById(d.getWarehouseId());
        WarehouseRefs.unchanged(w.getCode(), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "dock door");
        WarehouseRefs.unchanged(d.getCode(), r.code(), "code", "dock door");
        fill(d, w, r);
    }

    private void fill(DockDoor d, Warehouse w, Requests.DockDoorRequest r) {
        String staging = blankToNull(r.stagingZoneCode());
        Zone z = staging == null ? null : refs.zone(w, staging, "stagingZoneCode");
        d.update(Rules.oneOf(r.direction(), DockDoor.Direction.class, "direction"), z == null ? null : z.getId(),
                Rules.positive(r.maxTrailerLengthM(), "maxTrailerLengthM"));
    }

    @Override
    protected void describe(DockDoor d, Map<String, Object> v) {
        v.put("warehouseCode", refs.warehouseCode(d.getWarehouseId()));
        v.put("code", d.getCode());
        v.put("direction", d.getDirection().name());
        v.put("stagingZoneCode", d.getStagingZoneId() == null ? null : refs.zoneById(d.getStagingZoneId()).getCode());
        v.put("maxTrailerLengthM", Rules.num(d.getMaxTrailerLengthM()));
    }

    @Override
    public List<GovernedEntity> parents(DockDoor d) {
        List<GovernedEntity> p = new ArrayList<>();
        p.add(refs.warehouseById(d.getWarehouseId()));
        if (d.getStagingZoneId() != null) {
            p.add(refs.zoneById(d.getStagingZoneId()));
        }
        return p;
    }

    @Override
    public String summary(DockDoor d) {
        return refs.warehouseCode(d.getWarehouseId()) + " door " + d.getCode() + " (" + d.getDirection() + ")";
    }
}
