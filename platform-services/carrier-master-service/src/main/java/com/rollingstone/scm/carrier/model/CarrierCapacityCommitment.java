package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;

/** Loads of an equipment type a carrier commits to on a carrier lane on a day. */
@Entity
@Table(name = "carrier_capacity_commitment")
public class CarrierCapacityCommitment extends GovernedEntity {

    @Column(name = "carrier_lane_id", nullable = false)
    private Long carrierLaneId;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "capacity_date", nullable = false, columnDefinition = "date")
    private LocalDate capacityDate;

    @Column(name = "equipment_type_id", nullable = false)
    private Long equipmentTypeId;

    @Column(name = "committed_loads", nullable = false, columnDefinition = "int unsigned")
    private Integer committedLoads;

    @Column(name = "committed_weight_kg", precision = 20, scale = 6)
    private BigDecimal committedWeightKg;

    protected CarrierCapacityCommitment() {
    }

    public CarrierCapacityCommitment(String tenantId) {
        super(tenantId);
    }

    public Long getCarrierLaneId() { return carrierLaneId; }
    public void setCarrierLaneId(Long carrierLaneId) { this.carrierLaneId = carrierLaneId; }
    public LocalDate getCapacityDate() { return capacityDate; }
    public void setCapacityDate(LocalDate capacityDate) { this.capacityDate = capacityDate; }
    public Long getEquipmentTypeId() { return equipmentTypeId; }
    public void setEquipmentTypeId(Long equipmentTypeId) { this.equipmentTypeId = equipmentTypeId; }
    public Integer getCommittedLoads() { return committedLoads; }
    public void setCommittedLoads(Integer committedLoads) { this.committedLoads = committedLoads; }
    public BigDecimal getCommittedWeightKg() { return committedWeightKg; }
    public void setCommittedWeightKg(BigDecimal committedWeightKg) { this.committedWeightKg = committedWeightKg; }

    public interface Repository extends GovernedRepository<CarrierCapacityCommitment> {
        java.util.List<CarrierCapacityCommitment> findByTenantIdAndCarrierLaneId(String tenantId, Long carrierLaneId);
        java.util.List<CarrierCapacityCommitment> findByTenantIdAndEquipmentTypeId(String tenantId, Long equipmentTypeId);
    }
}
