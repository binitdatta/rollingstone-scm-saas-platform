package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A kind of material handling equipment (reach truck, pallet jack, conveyor, AMR ...). Part of the platform template. */
@Entity
@Table(name = "equipment_type")
public class EquipmentType extends CodedEntity {

    protected EquipmentType() {
    }

    public EquipmentType(String tenantId, String code) {
        super(tenantId, code);
    }

    public interface Repository extends CodedRepository<EquipmentType> {
    }
}
