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

/** A rack or shelving unit in an aisle. */
@Component
public class RackHandler extends DetailHandler<Rack, Requests.RackRequest> {

    private final Rack.Repository repository;
    private final Location.Repository locations;
    private final WarehouseRefs refs;

    public RackHandler(Lookups lookups, Rack.Repository repository, Location.Repository locations, WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.locations = locations;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.RACK; }
    @Override public Class<Requests.RackRequest> requestType() { return Requests.RackRequest.class; }
    @Override public Rack.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("zoneCode", "Zone", true, null).fixed(),
                FieldSpec.text("aisleCode", "Aisle", true, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the aisle, e.g. R03").fixed(),
                FieldSpec.options("rackType", "Rack type", Rules.RACK_TYPES, null).locked());
    }

    @Override
    public Rack create(String tenantId, Requests.RackRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        Aisle a = refs.aisle(w, refs.zone(w, r.zoneCode(), "zoneCode"), r.aisleCode());
        repository.findByTenantIdAndAisleIdAndCode(tenantId, a.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("RACK_EXISTS", "Aisle " + a.getCode() + " already has a rack " + r.code());
        });
        Rack rack = new Rack(tenantId, a.getId(), r.code());
        rack.update(Rules.oneOf(r.rackType(), Rules.RACK_TYPES, "rackType"));
        return rack;
    }

    @Override
    public void apply(Rack rack, Requests.RackRequest r) {
        Aisle a = refs.aisleById(rack.getAisleId());
        Zone z = refs.zoneById(a.getZoneId());
        WarehouseRefs.unchanged(refs.warehouseCode(z.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "rack");
        WarehouseRefs.unchanged(z.getCode(), WarehouseRefs.norm(r.zoneCode()), "zoneCode", "rack");
        WarehouseRefs.unchanged(a.getCode(), WarehouseRefs.norm(r.aisleCode()), "aisleCode", "rack");
        WarehouseRefs.unchanged(rack.getCode(), r.code(), "code", "rack");
        rack.update(Rules.oneOf(r.rackType(), Rules.RACK_TYPES, "rackType"));
    }

    @Override
    protected void describe(Rack rack, Map<String, Object> v) {
        Aisle a = refs.aisleById(rack.getAisleId());
        Zone z = refs.zoneById(a.getZoneId());
        v.put("warehouseCode", refs.warehouseCode(z.getWarehouseId()));
        v.put("zoneCode", z.getCode());
        v.put("aisleCode", a.getCode());
        v.put("code", rack.getCode());
        v.put("rackType", rack.getRackType());
    }

    @Override
    public List<GovernedEntity> parents(Rack rack) {
        return List.of(refs.aisleById(rack.getAisleId()));
    }

    @Override
    public long activeDependents(Rack rack) {
        return locations.countByTenantIdAndRackIdAndLifecycleStatus(rack.getTenantId(), rack.getId(), Lifecycle.ACTIVE);
    }

    @Override
    public String summary(Rack rack) {
        Aisle a = refs.aisleById(rack.getAisleId());
        return "aisle " + a.getCode() + " rack " + rack.getCode() + " (" + rack.getRackType() + ")";
    }
}
