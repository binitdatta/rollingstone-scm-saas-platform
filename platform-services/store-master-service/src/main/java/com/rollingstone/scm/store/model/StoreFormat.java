package com.rollingstone.scm.store.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * The kind of store (hypermarket, supermarket, convenience, express, dark store, outlet): what shoppers can expect and
 * how a store is planned. Part of the platform template.
 */
@Entity
@Table(name = "store_format")
public class StoreFormat extends CodedEntity {

    protected StoreFormat() {
    }

    public StoreFormat(String tenantId, String code) {
        super(tenantId, code);
    }

    public interface Repository extends CodedRepository<StoreFormat> {
    }
}
