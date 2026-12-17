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
 * A reusable wave. A wave of N orders has at least N lines, so maxOrderLines is never below maxOrders. Release rules
 * may carry a cutoffTime (HH:mm, warehouse local time).
 */
@Component
public class WaveTemplateHandler extends DetailHandler<WaveTemplate, Requests.WaveTemplateRequest> {

    private final WaveTemplate.Repository repository;
    private final WarehouseRefs refs;
    private final com.rollingstone.scm.warehouse.common.json.JsonSupport json;

    public WaveTemplateHandler(Lookups lookups, WaveTemplate.Repository repository, WarehouseRefs refs,
                               com.rollingstone.scm.warehouse.common.json.JsonSupport json) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.json = json;
    }

    @Override public MasterType type() { return MasterType.WAVE_TEMPLATE; }
    @Override public Class<Requests.WaveTemplateRequest> requestType() { return Requests.WaveTemplateRequest.class; }
    @Override public WaveTemplate.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the warehouse, e.g. ECOM-AM").fixed(),
                FieldSpec.options("fulfillmentType", "Fulfillment", List.of("ECOMMERCE", "STORE", "WHOLESALE", "TRANSFER", "MIXED"), null),
                FieldSpec.number("maxOrders", "Max orders", true, null),
                FieldSpec.number("maxOrderLines", "Max order lines", true, "At least max orders"),
                FieldSpec.json("selectionRules", "Selection rules (JSON object)", "e.g. {\"carrierCodes\": [\"UPS\"], \"priority\": \"STANDARD\"}"),
                FieldSpec.json("releaseRules", "Release rules (JSON object)", "e.g. {\"cutoffTime\": \"14:00\", \"autoRelease\": true}"));
    }

    @Override
    public WaveTemplate create(String tenantId, Requests.WaveTemplateRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        repository.findByTenantIdAndWarehouseIdAndCode(tenantId, w.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("WAVE_TEMPLATE_EXISTS", "Warehouse " + w.getCode() + " already has a wave template " + r.code());
        });
        WaveTemplate t = new WaveTemplate(tenantId, w.getId(), r.code());
        fill(t, r);
        return t;
    }

    @Override
    public void apply(WaveTemplate t, Requests.WaveTemplateRequest r) {
        WarehouseRefs.unchanged(refs.warehouseCode(t.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "wave template");
        WarehouseRefs.unchanged(t.getCode(), r.code(), "code", "wave template");
        fill(t, r);
    }

    private void fill(WaveTemplate t, Requests.WaveTemplateRequest r) {
        if (r.maxOrderLines() < r.maxOrders()) {
            throw new ApiException.BusinessRule("WAVE_LIMITS_INCONSISTENT", "maxOrderLines (" + r.maxOrderLines() + ") cannot be below maxOrders ("
                    + r.maxOrders() + "): every order has at least one line");
        }
        Rules.object(r.selectionRules(), "selectionRules", true);
        tools.jackson.databind.JsonNode release = Rules.object(r.releaseRules(), "releaseRules", false);
        Rules.cutoffTime(release);
        t.update(Rules.oneOf(r.fulfillmentType(), WaveTemplate.FulfillmentType.class, "fulfillmentType"), r.maxOrders(), r.maxOrderLines(),
                json.write(r.selectionRules()), release == null ? "{}" : json.write(release));
    }

    @Override
    protected void describe(WaveTemplate t, Map<String, Object> v) {
        v.put("warehouseCode", refs.warehouseCode(t.getWarehouseId()));
        v.put("code", t.getCode());
        v.put("fulfillmentType", t.getFulfillmentType().name());
        v.put("maxOrders", t.getMaxOrders());
        v.put("maxOrderLines", t.getMaxOrderLines());
        v.put("selectionRules", json.read(t.getSelectionRules()));
        v.put("releaseRules", json.read(t.getReleaseRules()));
    }

    @Override
    public List<GovernedEntity> parents(WaveTemplate t) {
        return List.of(refs.warehouseById(t.getWarehouseId()));
    }

    @Override
    public String summary(WaveTemplate t) {
        return refs.warehouseCode(t.getWarehouseId()) + " wave " + t.getCode() + " (" + t.getFulfillmentType() + ", " + t.getMaxOrders() + " orders)";
    }
}
