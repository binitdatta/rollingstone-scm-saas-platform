package com.rollingstone.scm.warehouseoutbound.model;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;

/** A reference record identified by a business code that other services store (e.g. currency USD, uom KG). */
@MappedSuperclass
public abstract class CodedEntity extends GovernedEntity {

    /** Immutable: other services hold this value, so changing it would silently break their data. */
    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "description", length = 1000)
    private String description;

    protected CodedEntity() {
    }

    protected CodedEntity(String tenantId, String code) {
        super(tenantId);
        this.code = code;
    }

    public void describe(String name, String description) {
        this.name = name;
        this.description = description;
    }

    public String getCode() { return code; }
    public String getName() { return name; }
    public String getDescription() { return description; }
}
