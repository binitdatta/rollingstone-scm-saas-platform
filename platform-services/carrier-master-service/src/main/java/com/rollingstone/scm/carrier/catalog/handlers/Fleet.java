package com.rollingstone.scm.carrier.catalog.handlers;

import java.time.LocalDate;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.model.CarrierCapacityCommitment;
import com.rollingstone.scm.carrier.model.CarrierEquipment;
import com.rollingstone.scm.carrier.model.CarrierLane;

/**
 * How many units of an equipment type a carrier has (its fleet) and how many it has committed on a day across all its
 * lanes. A carrier cannot commit more loads on one day than it has units of that type.
 */
@Component
public class Fleet {

    private final CarrierEquipment.Repository equipment;
    private final CarrierCapacityCommitment.Repository commitments;
    private final CarrierLane.Repository carrierLanes;

    public Fleet(CarrierEquipment.Repository equipment, CarrierCapacityCommitment.Repository commitments, CarrierLane.Repository carrierLanes) {
        this.equipment = equipment;
        this.commitments = commitments;
        this.carrierLanes = carrierLanes;
    }

    /** Units of the type in the carrier's live fleet records (DRAFT or ACTIVE), with one record's count replaced. */
    public int units(String tenantId, Long carrierId, Long typeId, Long replacedId, Integer replacedCount, boolean activeOnly) {
        int total = 0;
        for (CarrierEquipment e : equipment.findByTenantIdAndCarrierId(tenantId, carrierId)) {
            if (!e.getEquipmentTypeId().equals(typeId) || (activeOnly ? !e.isActive() : !Rules.pendingOrActive(e))) {
                continue;
            }
            total += e.getId().equals(replacedId) ? replacedCount : e.getAvailableCount();
        }
        if (replacedId == null && replacedCount != null) {
            total += replacedCount;
        }
        return total;
    }

    /** Loads of the type the carrier committed (DRAFT or ACTIVE) on a day over all its lanes, one commitment left out. */
    public int committed(String tenantId, Long carrierId, Long typeId, LocalDate day, Long excludedId) {
        int total = 0;
        for (CarrierLane lane : carrierLanes.findByTenantIdAndCarrierId(tenantId, carrierId)) {
            for (CarrierCapacityCommitment c : commitments.findByTenantIdAndCarrierLaneId(tenantId, lane.getId())) {
                if (c.getEquipmentTypeId().equals(typeId) && c.getCapacityDate().equals(day) && Rules.pendingOrActive(c)
                        && !c.getId().equals(excludedId)) {
                    total += c.getCommittedLoads();
                }
            }
        }
        return total;
    }

    /** The busiest day from {@code from} on: the most loads of the type committed on one day. */
    public int peakCommitted(String tenantId, Long carrierId, Long typeId, LocalDate from) {
        java.util.Map<LocalDate, Integer> perDay = new java.util.HashMap<>();
        for (CarrierLane lane : carrierLanes.findByTenantIdAndCarrierId(tenantId, carrierId)) {
            for (CarrierCapacityCommitment c : commitments.findByTenantIdAndCarrierLaneId(tenantId, lane.getId())) {
                if (c.getEquipmentTypeId().equals(typeId) && !c.getCapacityDate().isBefore(from) && Rules.pendingOrActive(c)) {
                    perDay.merge(c.getCapacityDate(), c.getCommittedLoads(), Integer::sum);
                }
            }
        }
        return perDay.values().stream().mapToInt(Integer::intValue).max().orElse(0);
    }
}
