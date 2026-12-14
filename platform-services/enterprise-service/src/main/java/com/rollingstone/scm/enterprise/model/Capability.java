package com.rollingstone.scm.enterprise.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Something a facility can do (cold storage, cross-dock, hazmat ...); from the platform template, extendable per tenant. */
@Entity
@Table(name = "capability")
public class Capability extends CodedEntity {


    protected Capability() {
    }

    public Capability(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update() {

    }



    public interface Repository extends CodedRepository<Capability> {

    }
}
