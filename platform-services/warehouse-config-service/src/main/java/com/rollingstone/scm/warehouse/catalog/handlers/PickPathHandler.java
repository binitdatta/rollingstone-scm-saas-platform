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

/** A walking route through pick locations. A path is approved only with at least two steps (DRAFT or ACTIVE). */
@Component
public class PickPathHandler extends DetailHandler<PickPath, Requests.PickPathRequest> {

    static final int MIN_STEPS = 2;

    private final PickPath.Repository repository;
    private final PickPathStep.Repository steps;
    private final WarehouseRefs refs;

    public PickPathHandler(Lookups lookups, PickPath.Repository repository, PickPathStep.Repository steps, WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.steps = steps;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.PICK_PATH; }
    @Override public Class<Requests.PickPathRequest> requestType() { return Requests.PickPathRequest.class; }
    @Override public PickPath.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the warehouse, e.g. AMB-MAIN").fixed(),
                FieldSpec.options("strategy", "Routing", Rules.PICK_PATH_STRATEGIES, "SEQUENCE = walk the steps in their order"));
    }

    @Override
    public PickPath create(String tenantId, Requests.PickPathRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        repository.findByTenantIdAndWarehouseIdAndCode(tenantId, w.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("PICK_PATH_EXISTS", "Warehouse " + w.getCode() + " already has a pick path " + r.code());
        });
        PickPath p = new PickPath(tenantId, w.getId(), r.code());
        p.update(Rules.oneOf(r.strategy(), Rules.PICK_PATH_STRATEGIES, "strategy"));
        return p;
    }

    @Override
    public void apply(PickPath p, Requests.PickPathRequest r) {
        WarehouseRefs.unchanged(refs.warehouseCode(p.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "pick path");
        WarehouseRefs.unchanged(p.getCode(), r.code(), "code", "pick path");
        p.update(Rules.oneOf(r.strategy(), Rules.PICK_PATH_STRATEGIES, "strategy"));
    }

    @Override
    public void readyToActivate(PickPath p) {
        long n = steps.countByTenantIdAndPickPathIdAndLifecycleStatusIn(p.getTenantId(), p.getId(), Rules.PENDING_OR_ACTIVE);
        if (n < MIN_STEPS) {
            throw new ApiException.BusinessRule("PATH_TOO_SHORT", "Pick path " + p.getCode() + " has " + n + " step(s); add at least " + MIN_STEPS
                    + " before it is approved");
        }
    }

    @Override
    protected void describe(PickPath p, Map<String, Object> v) {
        v.put("warehouseCode", refs.warehouseCode(p.getWarehouseId()));
        v.put("code", p.getCode());
        v.put("strategy", p.getStrategy());
        v.put("steps", steps.countByTenantIdAndPickPathIdAndLifecycleStatusIn(p.getTenantId(), p.getId(), Rules.PENDING_OR_ACTIVE));
    }

    @Override
    public List<GovernedEntity> parents(PickPath p) {
        return List.of(refs.warehouseById(p.getWarehouseId()));
    }

    @Override
    public long activeDependents(PickPath p) {
        return steps.countByTenantIdAndPickPathIdAndLifecycleStatus(p.getTenantId(), p.getId(), Lifecycle.ACTIVE);
    }

    @Override
    public String summary(PickPath p) {
        return refs.warehouseCode(p.getWarehouseId()) + " path " + p.getCode() + " (" + p.getStrategy() + ")";
    }
}
