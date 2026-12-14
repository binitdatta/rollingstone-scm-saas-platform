package com.rollingstone.scm.item.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A brand a product is sold under (own label or national brand). */
@Entity
@Table(name = "brand")
public class Brand extends CodedEntity {


    protected Brand() {
    }

    public Brand(String tenantId, String code) {
        super(tenantId, code);
    }


    public interface Repository extends CodedRepository<Brand> {
    }
}
