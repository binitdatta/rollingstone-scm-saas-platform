package com.rollingstone.scm.item.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** How an item must be handled: fragile, stackable (and how high), this side up. */
@Entity
@Table(name = "handling_profile")
public class HandlingProfile extends CodedEntity {

    @Column(name = "fragile", nullable = false)
    private Boolean fragile;

    @Column(name = "stackable", nullable = false)
    private Boolean stackable;

    @Column(name = "max_stack_count", columnDefinition = "smallint unsigned")
    private Integer maxStackCount;

    @Column(name = "requires_orientation", nullable = false)
    private Boolean requiresOrientation;

    protected HandlingProfile() {
    }

    public HandlingProfile(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Boolean fragile, Boolean stackable, Integer maxStackCount, Boolean requiresOrientation) {
        this.fragile = fragile;
        this.stackable = stackable;
        this.maxStackCount = maxStackCount;
        this.requiresOrientation = requiresOrientation;
    }

    public Boolean getFragile() { return fragile; }
    public Boolean getStackable() { return stackable; }
    public Integer getMaxStackCount() { return maxStackCount; }
    public Boolean getRequiresOrientation() { return requiresOrientation; }

    public interface Repository extends CodedRepository<HandlingProfile> {
    }
}
