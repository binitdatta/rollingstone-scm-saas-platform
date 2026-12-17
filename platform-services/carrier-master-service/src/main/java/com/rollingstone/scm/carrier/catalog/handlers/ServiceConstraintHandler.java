package com.rollingstone.scm.carrier.catalog.handlers;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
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
import com.rollingstone.scm.carrier.model.CarrierService;
import com.rollingstone.scm.carrier.model.CarrierService.Mode;
import com.rollingstone.scm.carrier.model.CarrierServiceConstraint;
import com.rollingstone.scm.carrier.model.EquipmentType;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * What a service accepts: weight, length and girth (parcel limits), hazardous goods and cold chain. One per service.
 * Small-package services need a weight limit. Allowing hazmat needs a valid HAZMAT_PERMIT of the carrier, and cold chain
 * on the road needs temperature-controlled equipment in its fleet - both checked when the limits are approved, and
 * when ACTIVE limits are edited.
 */
@Component
public class ServiceConstraintHandler extends DetailHandler<CarrierServiceConstraint, Requests.ServiceConstraintRequest> {

    private final CarrierServiceConstraint.Repository repository;
    private final CarrierEquipment.Repository equipment;
    private final EquipmentType.Repository types;
    private final CarrierRefs refs;
    private final CarrierQualification qualification;
    private final Clock clock;

    public ServiceConstraintHandler(Lookups lookups, CarrierServiceConstraint.Repository repository, CarrierEquipment.Repository equipment,
                                    EquipmentType.Repository types, CarrierRefs refs, CarrierQualification qualification, Clock clock) {
        super(lookups);
        this.repository = repository;
        this.equipment = equipment;
        this.types = types;
        this.refs = refs;
        this.qualification = qualification;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.SERVICE_CONSTRAINT; }
    @Override public Class<Requests.ServiceConstraintRequest> requestType() { return Requests.ServiceConstraintRequest.class; }
    @Override public CarrierServiceConstraint.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.text("serviceCode", "Service", true, "e.g. GROUND").fixed(),
                FieldSpec.decimal("maxWeightKg", "Max weight (kg)", false, "Per piece for parcel, per shipment otherwise; required for parcel and courier"),
                FieldSpec.decimal("maxLengthCm", "Max length (cm)", false, "Longest side"),
                FieldSpec.decimal("maxGirthCm", "Max length + girth (cm)", false, "Length + 2 x width + 2 x height"),
                FieldSpec.bool("hazmatAllowed", "Hazardous goods", "Needs a valid HAZMAT_PERMIT of the carrier"),
                FieldSpec.bool("coldChainAllowed", "Cold chain", "Road services need temperature-controlled equipment in the fleet"));
    }

    @Override
    public CarrierServiceConstraint create(String tenantId, Requests.ServiceConstraintRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        CarrierService service = refs.service(carrier, r.serviceCode());
        repository.findByTenantIdAndServiceId(tenantId, service.getId()).ifPresent(o -> {
            throw new ApiException.Conflict("CONSTRAINT_EXISTS", carrier.getCarrierCode() + " " + service.getServiceCode()
                    + " already has its limits (#" + o.getId() + ", " + o.getLifecycleStatus() + "); edit or reactivate them instead");
        });
        CarrierServiceConstraint c = new CarrierServiceConstraint(tenantId);
        c.setServiceId(service.getId());
        fill(c, r, service);
        return c;
    }

    @Override
    public void apply(CarrierServiceConstraint c, Requests.ServiceConstraintRequest r) {
        fill(c, r, refs.serviceById(c.getServiceId()));
        if (c.isActive()) {
            readyToActivate(c);     // ACTIVE limits change without a new approval: check now what approval would check
        }
    }

    private void fill(CarrierServiceConstraint c, Requests.ServiceConstraintRequest r, CarrierService service) {
        if (r.maxWeightKg() == null && smallPackage(service.getMode())) {
            throw new ApiException.BusinessRule("WEIGHT_LIMIT_REQUIRED", "A " + service.getMode() + " service needs maxWeightKg: what a"
                    + " sorter and a driver can handle per piece");
        }
        c.setMaxWeightKg(r.maxWeightKg());
        c.setMaxLengthCm(r.maxLengthCm());
        c.setMaxGirthCm(r.maxGirthCm());
        c.setHazmatAllowed(r.hazmatAllowed());
        c.setColdChainAllowed(r.coldChainAllowed());
    }

    @Override
    public void readyToActivate(CarrierServiceConstraint c) {
        CarrierService service = refs.serviceById(c.getServiceId());
        Carrier carrier = refs.carrierById(service.getCarrierId());
        if (c.isHazmatAllowed() && !qualification.hasDocument(carrier, Rules.HAZMAT_PERMIT, LocalDate.now(clock))) {
            throw new ApiException.BusinessRule("HAZMAT_PERMIT_REQUIRED", carrier.getCarrierCode() + " has no ACTIVE, valid HAZMAT_PERMIT:"
                    + " its services may not carry hazardous goods");
        }
        if (c.isColdChainAllowed() && !smallPackage(service.getMode())) {
            boolean reefer = equipment.findByTenantIdAndCarrierId(c.getTenantId(), carrier.getId()).stream()
                    .anyMatch(e -> e.isActive() && e.getAvailableCount() > 0
                            && types.findById(e.getEquipmentTypeId()).map(EquipmentType::isTemperatureControlled).orElse(false));
            if (!reefer) {
                throw new ApiException.BusinessRule("COLD_CHAIN_EQUIPMENT_REQUIRED", carrier.getCarrierCode() + " has no ACTIVE"
                        + " temperature-controlled equipment in its fleet: " + service.getServiceCode() + " cannot carry chilled goods");
            }
        }
    }

    private static boolean smallPackage(Mode mode) {
        return mode == Mode.PARCEL || mode == Mode.COURIER;
    }

    @Override
    protected void describe(CarrierServiceConstraint c, Map<String, Object> v) {
        CarrierService s = refs.serviceById(c.getServiceId());
        v.put("carrierCode", refs.carrierCode(s.getCarrierId()));
        v.put("serviceCode", s.getServiceCode());
        v.put("maxWeightKg", Rules.num(c.getMaxWeightKg()));
        v.put("maxLengthCm", Rules.num(c.getMaxLengthCm()));
        v.put("maxGirthCm", Rules.num(c.getMaxGirthCm()));
        v.put("hazmatAllowed", c.isHazmatAllowed());
        v.put("coldChainAllowed", c.isColdChainAllowed());
    }

    @Override
    public List<GovernedEntity> parents(CarrierServiceConstraint c) {
        return List.of(refs.serviceById(c.getServiceId()));
    }

    @Override
    public String summary(CarrierServiceConstraint c) {
        CarrierService s = refs.serviceById(c.getServiceId());
        return refs.carrierCode(s.getCarrierId()) + " " + s.getServiceCode() + " limits";
    }
}
