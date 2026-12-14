package com.rollingstone.scm.reference.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** What a unit measures (COUNT, MASS, LENGTH ...). Conversions only exist within one dimension. */
@Entity
@Table(name = "uom_dimension")
public class UomDimension extends CodedEntity {

    protected UomDimension() {
    }

    public UomDimension(String tenantId, String code) {
        super(tenantId, code);
    }

    public interface Repository extends CodedRepository<UomDimension> {
    }
}
