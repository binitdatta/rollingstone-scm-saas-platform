package com.rollingstone.scm.carrier.catalog.handlers;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.DetailHandler;
import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.Lookups;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierEquipment;
import com.rollingstone.scm.carrier.model.EquipmentType;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * Units of an equipment type a carrier can put on the road for the tenant (its fleet for us). The count may not drop
 * below what the carrier already committed on its busiest coming day: FLEET_BELOW_COMMITMENTS.
 */
@Component
public class CarrierEquipmentHandler extends DetailHandler<CarrierEquipment, Requests.CarrierEquipmentRequest> {

    private final CarrierEquipment.Repository repository;
    private final CarrierRefs refs;
    private final Fleet fleet;
    private final Clock clock;

    public CarrierEquipmentHandler(Lookups lookups, CarrierEquipment.Repository repository, CarrierRefs refs, Fleet fleet, Clock clock) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.fleet = fleet;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.CARRIER_EQUIPMENT; }
    @Override public Class<Requests.CarrierEquipmentRequest> requestType() { return Requests.CarrierEquipmentRequest.class; }
    @Override public CarrierEquipment.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.ref("equipmentTypeCode", "Equipment type", MasterType.EQUIPMENT_TYPE, null).fixed(),
                FieldSpec.text("equipmentCode", "Fleet code", true, "e.g. VANS-CHI").fixed(),
                FieldSpec.number("availableCount", "Units available", true, "How many the carrier can run for us"));
    }

    @Override
    public CarrierEquipment create(String tenantId, Requests.CarrierEquipmentRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        EquipmentType type = refs.equipmentType(tenantId, r.equipmentTypeCode());
        String code = r.equipmentCode().trim().toUpperCase(Locale.ROOT);
        repository.findByTenantIdAndCarrierIdAndEquipmentCode(tenantId, carrier.getId(), code).ifPresent(o -> {
            throw new ApiException.Conflict("EQUIPMENT_CODE_EXISTS", "Carrier " + carrier.getCarrierCode() + " already has fleet " + code + " (#" + o.getId() + ")");
        });
        CarrierEquipment e = new CarrierEquipment(tenantId);
        e.setCarrierId(carrier.getId());
        e.setEquipmentTypeId(type.getId());
        e.setEquipmentCode(code);
        e.setAvailableCount(r.availableCount());
        return e;
    }

    @Override
    public void apply(CarrierEquipment e, Requests.CarrierEquipmentRequest r) {
        LocalDate today = LocalDate.now(clock);
        int units = fleet.units(e.getTenantId(), e.getCarrierId(), e.getEquipmentTypeId(), e.getId(), r.availableCount(), false);
        int peak = fleet.peakCommitted(e.getTenantId(), e.getCarrierId(), e.getEquipmentTypeId(), today);
        if (units < peak) {
            throw new ApiException.BusinessRule("FLEET_BELOW_COMMITMENTS", "The carrier committed " + peak + " loads of "
                    + refs.equipmentTypeCode(e.getEquipmentTypeId()) + " on one coming day; its fleet would only have " + units
                    + ". Reduce the capacity commitments first");
        }
        e.setAvailableCount(r.availableCount());
    }

    @Override
    protected void describe(CarrierEquipment e, Map<String, Object> v) {
        v.put("carrierCode", refs.carrierCode(e.getCarrierId()));
        v.put("equipmentTypeCode", refs.equipmentTypeCode(e.getEquipmentTypeId()));
        v.put("equipmentCode", e.getEquipmentCode());
        v.put("availableCount", e.getAvailableCount());
    }

    @Override
    public List<GovernedEntity> parents(CarrierEquipment e) {
        return List.of(refs.carrierById(e.getCarrierId()), refs.equipmentTypeById(e.getEquipmentTypeId()));
    }

    @Override
    public String summary(CarrierEquipment e) {
        return refs.carrierCode(e.getCarrierId()) + " " + e.getAvailableCount() + " x " + refs.equipmentTypeCode(e.getEquipmentTypeId());
    }
}
