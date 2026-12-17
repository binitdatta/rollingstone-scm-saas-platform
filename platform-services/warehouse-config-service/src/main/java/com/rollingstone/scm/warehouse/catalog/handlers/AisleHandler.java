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

/** An aisle of a zone. Pickers walk aisles in traversal order (lowest first). */
@Component
public class AisleHandler extends DetailHandler<Aisle, Requests.AisleRequest> {

    private final Aisle.Repository repository;
    private final Rack.Repository racks;
    private final WarehouseRefs refs;

    public AisleHandler(Lookups lookups, Aisle.Repository repository, Rack.Repository racks, WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.racks = racks;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.AISLE; }
    @Override public Class<Requests.AisleRequest> requestType() { return Requests.AisleRequest.class; }
    @Override public Aisle.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("zoneCode", "Zone", true, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the zone, e.g. A01").fixed(),
                FieldSpec.number("traversalOrder", "Traversal order", true, "Order pickers walk the aisles in (lowest first)"));
    }

    @Override
    public Aisle create(String tenantId, Requests.AisleRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        Zone z = refs.zone(w, r.zoneCode(), "zoneCode");
        repository.findByTenantIdAndZoneIdAndCode(tenantId, z.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("AISLE_EXISTS", "Zone " + w.getCode() + "/" + z.getCode() + " already has an aisle " + r.code());
        });
        Aisle a = new Aisle(tenantId, z.getId(), r.code());
        a.update(r.traversalOrder());
        return a;
    }

    @Override
    public void apply(Aisle a, Requests.AisleRequest r) {
        Zone z = refs.zoneById(a.getZoneId());
        WarehouseRefs.unchanged(refs.warehouseCode(z.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "aisle");
        WarehouseRefs.unchanged(z.getCode(), WarehouseRefs.norm(r.zoneCode()), "zoneCode", "aisle");
        WarehouseRefs.unchanged(a.getCode(), r.code(), "code", "aisle");
        a.update(r.traversalOrder());
    }

    @Override
    protected void describe(Aisle a, Map<String, Object> v) {
        Zone z = refs.zoneById(a.getZoneId());
        v.put("warehouseCode", refs.warehouseCode(z.getWarehouseId()));
        v.put("zoneCode", z.getCode());
        v.put("code", a.getCode());
        v.put("traversalOrder", a.getTraversalOrder());
    }

    @Override
    public List<GovernedEntity> parents(Aisle a) {
        return List.of(refs.zoneById(a.getZoneId()));
    }

    @Override
    public long activeDependents(Aisle a) {
        return racks.countByTenantIdAndAisleIdAndLifecycleStatus(a.getTenantId(), a.getId(), Lifecycle.ACTIVE);
    }

    @Override
    public String summary(Aisle a) {
        Zone z = refs.zoneById(a.getZoneId());
        return refs.warehouseCode(z.getWarehouseId()) + "/" + z.getCode() + " aisle " + a.getCode();
    }
}
