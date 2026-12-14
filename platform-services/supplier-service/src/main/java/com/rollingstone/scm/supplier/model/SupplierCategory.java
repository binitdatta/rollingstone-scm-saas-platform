package com.rollingstone.scm.supplier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A kind of supplier (raw materials, packaging, finished goods, logistics services ...). Part of the platform template. */
@Entity
@Table(name = "supplier_category")
public class SupplierCategory extends CodedEntity {


    protected SupplierCategory() {
    }

    public SupplierCategory(String tenantId, String code) {
        super(tenantId, code);
    }


    public interface Repository extends CodedRepository<SupplierCategory> {
    }
}
