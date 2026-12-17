package com.rollingstone.scm.carrier.catalog.handlers;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.CodedHandler;
import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.Lookups;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.model.CarrierCapacityCommitment;
import com.rollingstone.scm.carrier.model.CarrierEquipment;
import com.rollingstone.scm.carrier.model.EquipmentType;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * A kind of transport equipment and what one unit carries (template type). Payload and cube are locked while ACTIVE:
 * capacity commitments were checked against them.
 */
@Component
public class EquipmentTypeHandler extends CodedHandler<EquipmentType, Requests.EquipmentTypeRequest> {

    private final EquipmentType.Repository repository;
    private final CarrierEquipment.Repository equipment;
    private final CarrierCapacityCommitment.Repository commitments;

    public EquipmentTypeHandler(Lookups lookups, EquipmentType.Repository repository, CarrierEquipment.Repository equipment,
                                CarrierCapacityCommitment.Repository commitments) {
        super(lookups);
        this.repository = repository;
        this.equipment = equipment;
        this.commitments = commitments;
    }

    @Override public MasterType type() { return MasterType.EQUIPMENT_TYPE; }
    @Override public Class<Requests.EquipmentTypeRequest> requestType() { return Requests.EquipmentTypeRequest.class; }
    @Override public EquipmentType.Repository repository() { return repository; }
    @Override protected EquipmentType newEntity(String tenantId, String code) { return new EquipmentType(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.decimal("maxPayloadKg", "Max payload (kg)", true, "What one unit may carry, e.g. 20000 for a 53' dry van").locked(),
                FieldSpec.decimal("maxCubeM3", "Max cube (m³)", true, "Load space, e.g. 100").locked(),
                FieldSpec.bool("temperatureControlled", "Temperature controlled", "Reefer: can carry chilled or frozen goods").locked());
    }

    @Override
    protected void applyFields(EquipmentType e, Requests.EquipmentTypeRequest r) {
        e.update(r.maxPayloadKg(), r.maxCubeM3(), r.temperatureControlled());
    }

    @Override
    protected void describe(EquipmentType e, Map<String, Object> v) {
        v.put("maxPayloadKg", Rules.num(e.getMaxPayloadKg()));
        v.put("maxCubeM3", Rules.num(e.getMaxCubeM3()));
        v.put("temperatureControlled", e.isTemperatureControlled());
    }

    @Override
    public long activeDependents(EquipmentType t) {
        return equipment.findByTenantIdAndEquipmentTypeId(t.getTenantId(), t.getId()).stream().filter(GovernedEntity::isActive).count()
                + commitments.findByTenantIdAndEquipmentTypeId(t.getTenantId(), t.getId()).stream().filter(GovernedEntity::isActive).count();
    }
}
