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
 * Segregation: may goods of a handling class (item-service handling profile: FRAGILE, HEAVY, NON_STACKABLE ...) be
 * stored in a location type of this warehouse? Without a rule they may; an ACTIVE rule decides. The handling class is
 * checked with item-service.
 */
@Component
public class StorageCompatibilityHandler extends DetailHandler<StorageCompatibility, Requests.StorageCompatibilityRequest> {

    private final StorageCompatibility.Repository repository;
    private final LocationType.Repository locationTypes;
    private final WarehouseRefs refs;
    private final OwnerServices owners;

    public StorageCompatibilityHandler(Lookups lookups, StorageCompatibility.Repository repository, LocationType.Repository locationTypes,
                                       WarehouseRefs refs, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.locationTypes = locationTypes;
        this.refs = refs;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.STORAGE_COMPATIBILITY; }
    @Override public Class<Requests.StorageCompatibilityRequest> requestType() { return Requests.StorageCompatibilityRequest.class; }
    @Override public StorageCompatibility.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.ref("locationTypeCode", "Location type", MasterType.LOCATION_TYPE, null).fixed(),
                FieldSpec.text("handlingClass", "Handling class", true, "From item data (handling profile): FRAGILE, HEAVY ...").fixed(),
                FieldSpec.bool("allowed", "Allowed", "Unticked = never store this class in this location type"));
    }

    @Override
    public StorageCompatibility create(String tenantId, Requests.StorageCompatibilityRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        LocationType t = lookups.require(locationTypes, tenantId, r.locationTypeCode(), MasterType.LOCATION_TYPE, "locationTypeCode");
        String handling = WarehouseRefs.norm(r.handlingClass());
        repository.findByTenantIdAndWarehouseIdAndLocationTypeIdAndHandlingClass(tenantId, w.getId(), t.getId(), handling).ifPresent(o -> {
            throw new ApiException.Conflict("RULE_EXISTS", "Warehouse " + w.getCode() + " already has a rule for " + handling + " in " + t.getCode()
                    + " (#" + o.getId() + "): edit that one");
        });
        owners.requireActive(tenantId, List.of(Ref.handlingProfile(handling, "handlingClass")));
        StorageCompatibility s = new StorageCompatibility(tenantId, w.getId(), t.getId(), handling);
        s.update(Boolean.TRUE.equals(r.allowed()));
        return s;
    }

    @Override
    public void apply(StorageCompatibility s, Requests.StorageCompatibilityRequest r) {
        WarehouseRefs.unchanged(refs.warehouseCode(s.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "storage rule");
        WarehouseRefs.unchanged(lookups.code(locationTypes, s.getLocationTypeId()), WarehouseRefs.norm(r.locationTypeCode()), "locationTypeCode", "storage rule");
        WarehouseRefs.unchanged(s.getHandlingClass(), WarehouseRefs.norm(r.handlingClass()), "handlingClass", "storage rule");
        s.update(Boolean.TRUE.equals(r.allowed()));
    }

    @Override
    protected void describe(StorageCompatibility s, Map<String, Object> v) {
        v.put("warehouseCode", refs.warehouseCode(s.getWarehouseId()));
        v.put("locationTypeCode", lookups.code(locationTypes, s.getLocationTypeId()));
        v.put("handlingClass", s.getHandlingClass());
        v.put("allowed", s.isAllowed());
    }

    @Override
    public List<GovernedEntity> parents(StorageCompatibility s) {
        return List.of(refs.warehouseById(s.getWarehouseId()), locationTypes.findById(s.getLocationTypeId()).orElseThrow());
    }

    @Override
    public String summary(StorageCompatibility s) {
        return refs.warehouseCode(s.getWarehouseId()) + ": " + s.getHandlingClass() + (s.isAllowed() ? " allowed in " : " NOT allowed in ")
                + lookups.code(locationTypes, s.getLocationTypeId());
    }
}
