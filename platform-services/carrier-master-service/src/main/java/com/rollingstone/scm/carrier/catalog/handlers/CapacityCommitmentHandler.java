package com.rollingstone.scm.carrier.catalog.handlers;

import java.math.BigDecimal;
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
import com.rollingstone.scm.carrier.model.CarrierCapacityCommitment;
import com.rollingstone.scm.carrier.model.CarrierLane;
import com.rollingstone.scm.carrier.model.EquipmentType;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * Loads of an equipment type a carrier commits to on a carrier lane on a day. The day lies inside the carrier lane's
 * period and not in the past; all its commitments of that type on one day fit its ACTIVE fleet (EXCEEDS_FLEET); the
 * committed weight fits the loads' payload (EXCEEDS_PAYLOAD).
 */
@Component
public class CapacityCommitmentHandler extends DetailHandler<CarrierCapacityCommitment, Requests.CapacityCommitmentRequest> {

    private final CarrierCapacityCommitment.Repository repository;
    private final CarrierRefs refs;
    private final Fleet fleet;
    private final Clock clock;

    public CapacityCommitmentHandler(Lookups lookups, CarrierCapacityCommitment.Repository repository, CarrierRefs refs, Fleet fleet, Clock clock) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.fleet = fleet;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.CAPACITY_COMMITMENT; }
    @Override public Class<Requests.CapacityCommitmentRequest> requestType() { return Requests.CapacityCommitmentRequest.class; }
    @Override public CarrierCapacityCommitment.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.number("carrierLaneId", "Carrier lane (id)", true, null).fixed(),
                FieldSpec.of("capacityDate", "Day", "DATE", true, null).fixed(),
                FieldSpec.ref("equipmentTypeCode", "Equipment type", MasterType.EQUIPMENT_TYPE, null).fixed(),
                FieldSpec.number("committedLoads", "Loads", true, "At most the carrier's ACTIVE fleet of the type, over all its lanes that day"),
                FieldSpec.decimal("committedWeightKg", "Weight (kg)", false, "At most loads x the type's payload"));
    }

    @Override
    public CarrierCapacityCommitment create(String tenantId, Requests.CapacityCommitmentRequest r) {
        CarrierLane lane = refs.carrierLane(tenantId, r.carrierLaneId());
        EquipmentType type = refs.equipmentType(tenantId, r.equipmentTypeCode());
        if (r.capacityDate().isBefore(LocalDate.now(clock))) {
            throw new ApiException.BusinessRule("DATE_IN_PAST", "capacityDate " + r.capacityDate() + " has passed: commit capacity for coming days");
        }
        if (!Rules.covers(lane.getValidFrom(), lane.getValidTo(), r.capacityDate())) {
            throw new ApiException.BusinessRule("OUTSIDE_LANE_VALIDITY", refs.carrierLaneLabel(lane.getId()) + " runs " + lane.getValidFrom()
                    + " to " + (lane.getValidTo() == null ? "open" : lane.getValidTo()) + "; " + r.capacityDate() + " is outside");
        }
        repository.findByTenantIdAndCarrierLaneId(tenantId, lane.getId()).stream()
                .filter(o -> o.getCapacityDate().equals(r.capacityDate()) && o.getEquipmentTypeId().equals(type.getId()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("CAPACITY_EXISTS", refs.carrierLaneLabel(lane.getId()) + " already has " + type.getCode()
                            + " capacity on " + r.capacityDate() + " (#" + o.getId() + ", " + o.getLifecycleStatus() + "); edit it instead");
                });
        CarrierCapacityCommitment c = new CarrierCapacityCommitment(tenantId);
        c.setCarrierLaneId(lane.getId());
        c.setCapacityDate(r.capacityDate());
        c.setEquipmentTypeId(type.getId());
        fill(c, r, lane, type);
        return c;
    }

    @Override
    public void apply(CarrierCapacityCommitment c, Requests.CapacityCommitmentRequest r) {
        fill(c, r, refs.carrierLaneById(c.getCarrierLaneId()), refs.equipmentTypeById(c.getEquipmentTypeId()));
    }

    private void fill(CarrierCapacityCommitment c, Requests.CapacityCommitmentRequest r, CarrierLane lane, EquipmentType type) {
        String t = c.getTenantId();
        int units = fleet.units(t, lane.getCarrierId(), type.getId(), null, null, true);
        if (units == 0) {
            throw new ApiException.BusinessRule("EQUIPMENT_NOT_IN_FLEET", refs.carrierCode(lane.getCarrierId()) + " has no ACTIVE "
                    + type.getCode() + " in its fleet");
        }
        int others = fleet.committed(t, lane.getCarrierId(), type.getId(), c.getCapacityDate(), c.getId());
        if (others + r.committedLoads() > units) {
            throw new ApiException.BusinessRule("EXCEEDS_FLEET", refs.carrierCode(lane.getCarrierId()) + " has " + units + " x " + type.getCode()
                    + " and already committed " + others + " on " + c.getCapacityDate() + "; " + r.committedLoads() + " more do not fit");
        }
        if (r.committedWeightKg() != null) {
            BigDecimal max = type.getMaxPayloadKg().multiply(BigDecimal.valueOf(r.committedLoads()));
            if (r.committedWeightKg().compareTo(max) > 0) {
                throw new ApiException.BusinessRule("EXCEEDS_PAYLOAD", r.committedLoads() + " x " + type.getCode() + " carry at most "
                        + Rules.plain(max) + " kg; " + Rules.plain(r.committedWeightKg()) + " kg do not fit");
            }
        }
        c.setCommittedLoads(r.committedLoads());
        c.setCommittedWeightKg(r.committedWeightKg());
    }

    @Override
    protected void describe(CarrierCapacityCommitment c, Map<String, Object> v) {
        v.put("carrierLaneId", c.getCarrierLaneId());
        v.put("carrierLane", refs.carrierLaneLabel(c.getCarrierLaneId()));
        v.put("capacityDate", c.getCapacityDate());
        v.put("equipmentTypeCode", refs.equipmentTypeCode(c.getEquipmentTypeId()));
        v.put("committedLoads", c.getCommittedLoads());
        v.put("committedWeightKg", Rules.num(c.getCommittedWeightKg()));
    }

    @Override
    public List<GovernedEntity> parents(CarrierCapacityCommitment c) {
        return List.of(refs.carrierLaneById(c.getCarrierLaneId()), refs.equipmentTypeById(c.getEquipmentTypeId()));
    }

    @Override
    public String summary(CarrierCapacityCommitment c) {
        return refs.carrierLaneLabel(c.getCarrierLaneId()) + " " + c.getCapacityDate() + ": " + c.getCommittedLoads() + " x "
                + refs.equipmentTypeCode(c.getEquipmentTypeId());
    }
}
