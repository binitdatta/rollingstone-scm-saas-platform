package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Kind of organization unit (division, region, operations, ...); from the platform template, extendable per tenant. */
@Entity
@Table(name = "organization_type")
public class OrganizationType extends CodedEntity {


    protected OrganizationType() {
    }

    public OrganizationType(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update() {

    }



    public interface Repository extends CodedRepository<OrganizationType> {

    }
}
