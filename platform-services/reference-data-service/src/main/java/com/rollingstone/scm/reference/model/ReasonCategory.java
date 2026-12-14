package com.rollingstone.scm.reference.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Groups reason codes (inventory adjustment, return, quality hold ...). */
@Entity
@Table(name = "reason_category")
public class ReasonCategory extends CodedEntity {

    protected ReasonCategory() {
    }

    public ReasonCategory(String tenantId, String code) {
        super(tenantId, code);
    }

    public interface Repository extends CodedRepository<ReasonCategory> {
    }
}
