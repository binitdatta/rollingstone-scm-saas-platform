package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Kind of facility (distribution center, store, plant, ...); from the platform template, extendable per tenant. */
@Entity
@Table(name = "facility_type")
public class FacilityType extends CodedEntity {


    protected FacilityType() {
    }

    public FacilityType(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update() {

    }



    public interface Repository extends CodedRepository<FacilityType> {

    }
}
