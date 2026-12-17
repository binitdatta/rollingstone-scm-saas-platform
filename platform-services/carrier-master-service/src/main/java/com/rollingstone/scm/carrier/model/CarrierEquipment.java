package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** How many units of an equipment type a carrier can put on the road for the tenant. */
@Entity
@Table(name = "carrier_equipment")
public class CarrierEquipment extends GovernedEntity {

    @Column(name = "carrier_id", nullable = false)
    private Long carrierId;

    @Column(name = "equipment_type_id", nullable = false)
    private Long equipmentTypeId;

    @Column(name = "equipment_code", nullable = false)
    private String equipmentCode;

    @Column(name = "available_count", nullable = false, columnDefinition = "int unsigned")
    private Integer availableCount;

    protected CarrierEquipment() {
    }

    public CarrierEquipment(String tenantId) {
        super(tenantId);
    }

    public Long getCarrierId() { return carrierId; }
    public void setCarrierId(Long carrierId) { this.carrierId = carrierId; }
    public Long getEquipmentTypeId() { return equipmentTypeId; }
    public void setEquipmentTypeId(Long equipmentTypeId) { this.equipmentTypeId = equipmentTypeId; }
    public String getEquipmentCode() { return equipmentCode; }
    public void setEquipmentCode(String equipmentCode) { this.equipmentCode = equipmentCode; }
    public Integer getAvailableCount() { return availableCount; }
    public void setAvailableCount(Integer availableCount) { this.availableCount = availableCount; }

    public interface Repository extends GovernedRepository<CarrierEquipment> {
        java.util.List<CarrierEquipment> findByTenantIdAndCarrierId(String tenantId, Long carrierId);
        java.util.List<CarrierEquipment> findByTenantIdAndEquipmentTypeId(String tenantId, Long equipmentTypeId);
        java.util.Optional<CarrierEquipment> findByTenantIdAndCarrierIdAndEquipmentCode(String tenantId, Long carrierId, String equipmentCode);
    }
}
