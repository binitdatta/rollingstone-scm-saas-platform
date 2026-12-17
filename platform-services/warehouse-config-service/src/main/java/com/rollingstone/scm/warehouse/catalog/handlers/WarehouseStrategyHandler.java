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
 * A putaway, allocation, picking or replenishment strategy. {@code rules.method} names a method its type knows (FEFO
 * for allocation, MIN_MAX for replenishment ...). Strategies of one warehouse and type are tried by priority, so two
 * live strategies may not share a priority in overlapping periods.
 */
@Component
public class WarehouseStrategyHandler extends DetailHandler<WarehouseStrategy, Requests.WarehouseStrategyRequest> {

    private final WarehouseStrategy.Repository repository;
    private final WarehouseRefs refs;
    private final com.rollingstone.scm.warehouse.common.json.JsonSupport json;

    public WarehouseStrategyHandler(Lookups lookups, WarehouseStrategy.Repository repository, WarehouseRefs refs,
                                    com.rollingstone.scm.warehouse.common.json.JsonSupport json) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.json = json;
    }

    @Override public MasterType type() { return MasterType.WAREHOUSE_STRATEGY; }
    @Override public Class<Requests.WarehouseStrategyRequest> requestType() { return Requests.WarehouseStrategyRequest.class; }
    @Override public WarehouseStrategy.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.options("strategyType", "Strategy type", List.of("PUTAWAY", "ALLOCATION", "PICKING", "REPLENISHMENT"), null).fixed(),
                FieldSpec.text("code", "Code", true, "e.g. FEFO-FOOD").fixed(),
                FieldSpec.number("priority", "Priority", true, "1 = tried first"),
                FieldSpec.json("rules", "Rules (JSON object)", "e.g. {\"method\": \"FEFO\", \"minRemainingShelfLifeDays\": 30}").locked(),
                FieldSpec.of("effectiveFrom", "Effective from", "DATETIME", true, "ISO instant, e.g. 2027-01-01T06:00:00Z").fixed(),
                FieldSpec.of("effectiveTo", "Effective until (exclusive)", "DATETIME", false, "Empty = open-ended"));
    }

    @Override
    public WarehouseStrategy create(String tenantId, Requests.WarehouseStrategyRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        WarehouseStrategy.StrategyType type = Rules.oneOf(r.strategyType(), WarehouseStrategy.StrategyType.class, "strategyType");
        repository.findByTenantIdAndWarehouseIdAndStrategyType(tenantId, w.getId(), type).stream()
                .filter(o -> o.getCode().equals(r.code()) && o.getEffectiveFrom().equals(r.effectiveFrom()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("STRATEGY_EXISTS", type + " strategy " + r.code() + " from " + r.effectiveFrom() + " already exists (#"
                            + o.getId() + ")");
                });
        WarehouseStrategy s = new WarehouseStrategy(tenantId, w.getId(), type, r.code());
        fill(s, r);
        return s;
    }

    @Override
    public void apply(WarehouseStrategy s, Requests.WarehouseStrategyRequest r) {
        WarehouseRefs.unchanged(refs.warehouseCode(s.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "strategy");
        WarehouseRefs.unchanged(s.getStrategyType().name(), WarehouseRefs.norm(r.strategyType()), "strategyType", "strategy");
        WarehouseRefs.unchanged(s.getCode(), r.code(), "code", "strategy");
        WarehouseRefs.unchanged(s.getEffectiveFrom(), r.effectiveFrom(), "effectiveFrom", "strategy");
        fill(s, r);
    }

    private void fill(WarehouseStrategy s, Requests.WarehouseStrategyRequest r) {
        Rules.strategyMethod(s.getStrategyType(), r.rules());
        Rules.period(r.effectiveFrom(), r.effectiveTo());
        repository.findByTenantIdAndWarehouseIdAndStrategyType(s.getTenantId(), s.getWarehouseId(), s.getStrategyType()).stream()
                .filter(o -> !o.getId().equals(s.getId()) && Rules.PENDING_OR_ACTIVE.contains(o.getLifecycleStatus()))
                .filter(o -> o.getPriority().equals(r.priority()))
                .filter(o -> Rules.overlaps(o.getEffectiveFrom(), o.getEffectiveTo(), r.effectiveFrom(), r.effectiveTo()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.BusinessRule("PRIORITY_TAKEN", "Priority " + r.priority() + " is already used by " + s.getStrategyType()
                            + " strategy " + o.getCode() + " in an overlapping period: give each strategy its own priority");
                });
        s.update(r.priority(), json.write(r.rules()), r.effectiveFrom(), r.effectiveTo());
    }

    @Override
    protected void describe(WarehouseStrategy s, Map<String, Object> v) {
        v.put("warehouseCode", refs.warehouseCode(s.getWarehouseId()));
        v.put("strategyType", s.getStrategyType().name());
        v.put("code", s.getCode());
        v.put("priority", s.getPriority());
        v.put("rules", s.getRules() == null ? null : json.read(s.getRules()));
        v.put("effectiveFrom", s.getEffectiveFrom());
        v.put("effectiveTo", s.getEffectiveTo());
    }

    @Override
    public List<GovernedEntity> parents(WarehouseStrategy s) {
        return List.of(refs.warehouseById(s.getWarehouseId()));
    }

    @Override
    public String summary(WarehouseStrategy s) {
        return refs.warehouseCode(s.getWarehouseId()) + " " + s.getStrategyType() + " " + s.getCode() + " (priority " + s.getPriority() + ")";
    }
}
