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
 * A stop on a pick path: a location of the same warehouse whose type is pickable. A sequence number and a location
 * each appear once per path.
 */
@Component
public class PickPathStepHandler extends DetailHandler<PickPathStep, Requests.PickPathStepRequest> {

    private final PickPathStep.Repository repository;
    private final LocationType.Repository locationTypes;
    private final WarehouseRefs refs;

    public PickPathStepHandler(Lookups lookups, PickPathStep.Repository repository, LocationType.Repository locationTypes, WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.locationTypes = locationTypes;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.PICK_PATH_STEP; }
    @Override public Class<Requests.PickPathStepRequest> requestType() { return Requests.PickPathStepRequest.class; }
    @Override public PickPathStep.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("pickPathCode", "Pick path", true, null).fixed(),
                FieldSpec.number("sequenceNo", "Sequence", true, "1 = first stop"),
                FieldSpec.text("zoneCode", "Zone", true, null),
                FieldSpec.text("locationCode", "Location", true, "A location whose type is pickable"));
    }

    @Override
    public PickPathStep create(String tenantId, Requests.PickPathStepRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        PickPath p = refs.pickPath(w, r.pickPathCode());
        PickPathStep s = new PickPathStep(tenantId, p.getId());
        fill(s, w, p, r);
        return s;
    }

    @Override
    public void apply(PickPathStep s, Requests.PickPathStepRequest r) {
        PickPath p = refs.pickPathById(s.getPickPathId());
        Warehouse w = refs.warehouseById(p.getWarehouseId());
        WarehouseRefs.unchanged(w.getCode(), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "pick path step");
        WarehouseRefs.unchanged(p.getCode(), WarehouseRefs.norm(r.pickPathCode()), "pickPathCode", "pick path step");
        fill(s, w, p, r);
    }

    private void fill(PickPathStep s, Warehouse w, PickPath p, Requests.PickPathStepRequest r) {
        Location l = refs.location(w, refs.zone(w, r.zoneCode(), "zoneCode"), r.locationCode());
        LocationType t = locationTypes.findById(l.getLocationTypeId()).orElseThrow();
        if (!t.isPickable()) {
            throw new ApiException.BusinessRule("LOCATION_NOT_PICKABLE", "Location " + refs.locationAddress(l) + " is a " + t.getCode()
                    + " location, which is not pickable");
        }
        repository.findByTenantIdAndPickPathIdAndSequenceNo(s.getTenantId(), p.getId(), r.sequenceNo())
                .filter(o -> !o.getId().equals(s.getId()) && Rules.live(o))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("SEQUENCE_TAKEN", "Step " + r.sequenceNo() + " of path " + p.getCode() + " is already "
                            + refs.locationAddress(refs.locationById(o.getLocationId())));
                });
        repository.findByTenantIdAndPickPathIdAndLocationId(s.getTenantId(), p.getId(), l.getId())
                .filter(o -> !o.getId().equals(s.getId()) && Rules.live(o))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("LOCATION_ALREADY_ON_PATH", refs.locationAddress(l) + " is already step " + o.getSequenceNo()
                            + " of path " + p.getCode());
                });
        s.update(l.getId(), r.sequenceNo());
    }

    @Override
    protected void describe(PickPathStep s, Map<String, Object> v) {
        PickPath p = refs.pickPathById(s.getPickPathId());
        Location l = refs.locationById(s.getLocationId());
        v.put("warehouseCode", refs.warehouseCode(p.getWarehouseId()));
        v.put("pickPathCode", p.getCode());
        v.put("sequenceNo", s.getSequenceNo());
        v.put("zoneCode", refs.zoneById(l.getZoneId()).getCode());
        v.put("locationCode", l.getCode());
    }

    @Override
    public List<GovernedEntity> parents(PickPathStep s) {
        return List.of(refs.pickPathById(s.getPickPathId()), refs.locationById(s.getLocationId()));
    }

    @Override
    public String summary(PickPathStep s) {
        return refs.pickPathById(s.getPickPathId()).getCode() + " #" + s.getSequenceNo() + " " + refs.locationAddress(refs.locationById(s.getLocationId()));
    }
}
