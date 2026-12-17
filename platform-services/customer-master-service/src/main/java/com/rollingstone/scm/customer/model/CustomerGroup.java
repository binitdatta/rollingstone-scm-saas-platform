package com.rollingstone.scm.customer.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A segment of customers (retail consumers, key accounts, wholesale...). The standard groups come from the platform template. */
@Entity
@Table(name = "customer_group")
public class CustomerGroup extends CodedEntity {

    protected CustomerGroup() {
    }

    public CustomerGroup(String tenantId, String code) {
        super(tenantId, code);
    }

    public interface Repository extends CodedRepository<CustomerGroup> {
    }
}
