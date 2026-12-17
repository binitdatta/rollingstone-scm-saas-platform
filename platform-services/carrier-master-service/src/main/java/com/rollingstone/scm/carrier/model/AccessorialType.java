package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * An extra service a carrier may charge for on top of the line haul: liftgate, residential delivery, inside delivery,
 * appointment, detention, hazardous goods. Part of the platform template; what it costs is in each contract.
 */
@Entity
@Table(name = "accessorial_type")
public class AccessorialType extends CodedEntity {

    protected AccessorialType() {
    }

    public AccessorialType(String tenantId, String code) {
        super(tenantId, code);
    }

    public interface Repository extends CodedRepository<AccessorialType> {
    }
}
