package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A kind of zone (receiving, reserve, forward pick, packing, shipping, quarantine ...). Part of the platform template. */
@Entity
@Table(name = "zone_type")
public class ZoneType extends CodedEntity {

    protected ZoneType() {
    }

    public ZoneType(String tenantId, String code) {
        super(tenantId, code);
    }

    public interface Repository extends CodedRepository<ZoneType> {
    }
}
