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

/** A trailer parking slot, gate or hold area in a warehouse's yard. */
@Component
public class YardPositionHandler extends DetailHandler<YardPosition, Requests.YardPositionRequest> {

    private final YardPosition.Repository repository;
    private final WarehouseRefs refs;

    public YardPositionHandler(Lookups lookups, YardPosition.Repository repository, WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.YARD_POSITION; }
    @Override public Class<Requests.YardPositionRequest> requestType() { return Requests.YardPositionRequest.class; }
    @Override public YardPosition.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the warehouse, e.g. P-014").fixed(),
                FieldSpec.options("positionType", "Type", List.of("PARKING", "GATE", "HOLD"), null));
    }

    @Override
    public YardPosition create(String tenantId, Requests.YardPositionRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        repository.findByTenantIdAndWarehouseIdAndCode(tenantId, w.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("YARD_POSITION_EXISTS", "Warehouse " + w.getCode() + " already has a yard position " + r.code());
        });
        YardPosition y = new YardPosition(tenantId, w.getId(), r.code());
        y.update(Rules.oneOf(r.positionType(), YardPosition.PositionType.class, "positionType"));
        return y;
    }

    @Override
    public void apply(YardPosition y, Requests.YardPositionRequest r) {
        WarehouseRefs.unchanged(refs.warehouseCode(y.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "yard position");
        WarehouseRefs.unchanged(y.getCode(), r.code(), "code", "yard position");
        y.update(Rules.oneOf(r.positionType(), YardPosition.PositionType.class, "positionType"));
    }

    @Override
    protected void describe(YardPosition y, Map<String, Object> v) {
        v.put("warehouseCode", refs.warehouseCode(y.getWarehouseId()));
        v.put("code", y.getCode());
        v.put("positionType", y.getPositionType().name());
    }

    @Override
    public List<GovernedEntity> parents(YardPosition y) {
        return List.of(refs.warehouseById(y.getWarehouseId()));
    }

    @Override
    public String summary(YardPosition y) {
        return refs.warehouseCode(y.getWarehouseId()) + " yard " + y.getCode() + " (" + y.getPositionType() + ")";
    }
}
