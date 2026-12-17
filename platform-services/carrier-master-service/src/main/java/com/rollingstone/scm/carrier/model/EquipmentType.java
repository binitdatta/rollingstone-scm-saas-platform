package com.rollingstone.scm.carrier.model;

import java.math.BigDecimal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * A kind of transport equipment and what one unit can carry: 53' dry van, reefer, flatbed, 40' high-cube container,
 * parcel van. Part of the platform template; capacity commitments and fleets count units of a type.
 */
@Entity
@Table(name = "carrier_equipment_type")
public class EquipmentType extends CodedEntity {

    @Column(name = "max_payload_kg", nullable = false, precision = 20, scale = 6)
    private BigDecimal maxPayloadKg;

    @Column(name = "max_cube_m3", nullable = false, precision = 20, scale = 6)
    private BigDecimal maxCubeM3;

    @Column(name = "temperature_controlled", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean temperatureControlled;

    protected EquipmentType() {
    }

    public EquipmentType(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(BigDecimal maxPayloadKg, BigDecimal maxCubeM3, boolean temperatureControlled) {
        this.maxPayloadKg = maxPayloadKg;
        this.maxCubeM3 = maxCubeM3;
        this.temperatureControlled = temperatureControlled;
    }

    public BigDecimal getMaxPayloadKg() { return maxPayloadKg; }
    public BigDecimal getMaxCubeM3() { return maxCubeM3; }
    public boolean isTemperatureControlled() { return Boolean.TRUE.equals(temperatureControlled); }

    public interface Repository extends CodedRepository<EquipmentType> {
    }
}
