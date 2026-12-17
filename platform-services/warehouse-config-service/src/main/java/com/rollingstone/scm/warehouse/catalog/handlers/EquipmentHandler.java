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

/** A piece of equipment of a warehouse. A serial number identifies one machine: it is never used twice in a tenant. */
@Component
public class EquipmentHandler extends DetailHandler<Equipment, Requests.EquipmentRequest> {

    private final Equipment.Repository repository;
    private final EquipmentType.Repository types;
    private final WarehouseRefs refs;

    public EquipmentHandler(Lookups lookups, Equipment.Repository repository, EquipmentType.Repository types, WarehouseRefs refs) {
        super(lookups);
        this.repository = repository;
        this.types = types;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.EQUIPMENT; }
    @Override public Class<Requests.EquipmentRequest> requestType() { return Requests.EquipmentRequest.class; }
    @Override public Equipment.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("code", "Code", true, "Unique in the warehouse, e.g. RT-04").fixed(),
                FieldSpec.ref("equipmentTypeCode", "Equipment type", MasterType.EQUIPMENT_TYPE, null).locked(),
                FieldSpec.text("serialNumber", "Serial number", false, null).locked(),
                FieldSpec.decimal("maxLoadKg", "Max load (kg)", false, null));
    }

    @Override
    public Equipment create(String tenantId, Requests.EquipmentRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        repository.findByTenantIdAndWarehouseIdAndCode(tenantId, w.getId(), r.code()).ifPresent(o -> {
            throw new ApiException.Conflict("EQUIPMENT_EXISTS", "Warehouse " + w.getCode() + " already has equipment " + r.code());
        });
        Equipment e = new Equipment(tenantId, w.getId(), r.code());
        fill(e, r);
        return e;
    }

    @Override
    public void apply(Equipment e, Requests.EquipmentRequest r) {
        WarehouseRefs.unchanged(refs.warehouseCode(e.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "piece of equipment");
        WarehouseRefs.unchanged(e.getCode(), r.code(), "code", "piece of equipment");
        fill(e, r);
    }

    private void fill(Equipment e, Requests.EquipmentRequest r) {
        EquipmentType t = lookups.require(types, e.getTenantId(), r.equipmentTypeCode(), MasterType.EQUIPMENT_TYPE, "equipmentTypeCode");
        String serial = blankToNull(r.serialNumber());
        if (serial != null) {
            repository.findByTenantIdAndSerialNumber(e.getTenantId(), serial).stream()
                    .filter(o -> !o.getId().equals(e.getId()) && Rules.live(o))
                    .findFirst()
                    .ifPresent(o -> {
                        throw new ApiException.Conflict("DUPLICATE_SERIAL_NUMBER", "Serial number " + serial + " belongs to "
                                + refs.warehouseCode(o.getWarehouseId()) + "/" + o.getCode());
                    });
        }
        e.update(t.getId(), serial, Rules.positive(r.maxLoadKg(), "maxLoadKg"));
    }

    @Override
    protected void describe(Equipment e, Map<String, Object> v) {
        v.put("warehouseCode", refs.warehouseCode(e.getWarehouseId()));
        v.put("code", e.getCode());
        v.put("equipmentTypeCode", lookups.code(types, e.getEquipmentTypeId()));
        v.put("serialNumber", e.getSerialNumber());
        v.put("maxLoadKg", Rules.num(e.getMaxLoadKg()));
    }

    @Override
    public List<GovernedEntity> parents(Equipment e) {
        return List.of(refs.warehouseById(e.getWarehouseId()), types.findById(e.getEquipmentTypeId()).orElseThrow());
    }

    @Override
    public String summary(Equipment e) {
        return refs.warehouseCode(e.getWarehouseId()) + "/" + e.getCode() + " (" + lookups.code(types, e.getEquipmentTypeId()) + ")";
    }
}
