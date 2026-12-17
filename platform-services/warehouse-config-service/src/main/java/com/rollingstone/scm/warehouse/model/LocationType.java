package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * A kind of storage location and what may happen there: picked from, reserved for orders, holding several items or
 * several lots of one item. Part of the platform template (bulk floor, pallet rack, carton flow, shelf, quarantine ...).
 */
@Entity
@Table(name = "location_type")
public class LocationType extends CodedEntity {

    @Column(name = "pickable", nullable = false)
    private Boolean pickable;

    @Column(name = "reservable", nullable = false)
    private Boolean reservable;

    @Column(name = "mixed_item_allowed", nullable = false)
    private Boolean mixedItemAllowed;

    @Column(name = "mixed_lot_allowed", nullable = false)
    private Boolean mixedLotAllowed;

    protected LocationType() {
    }

    public LocationType(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(boolean pickable, boolean reservable, boolean mixedItemAllowed, boolean mixedLotAllowed) {
        this.pickable = pickable;
        this.reservable = reservable;
        this.mixedItemAllowed = mixedItemAllowed;
        this.mixedLotAllowed = mixedLotAllowed;
    }

    public boolean isPickable() { return Boolean.TRUE.equals(pickable); }
    public boolean isReservable() { return Boolean.TRUE.equals(reservable); }
    public boolean isMixedItemAllowed() { return Boolean.TRUE.equals(mixedItemAllowed); }
    public boolean isMixedLotAllowed() { return Boolean.TRUE.equals(mixedLotAllowed); }

    public interface Repository extends CodedRepository<LocationType> {
    }
}
