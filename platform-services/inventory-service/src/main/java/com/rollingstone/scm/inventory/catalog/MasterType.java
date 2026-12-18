package com.rollingstone.scm.inventory.catalog;

import java.util.Arrays;
import java.util.Optional;

/**
 * The setup records of inventory that are kept like master data (list, create, edit, life cycle, history). Stock
 * itself - balances, transactions, allocations, holds, counts - is not here: it changes only through stock commands.
 * {@code path} is the REST collection (/api/v1/{path}), {@code aggregate} the event aggregate type. Coded types are
 * addressed by code, the others by numeric id.
 */
public enum MasterType {
    INVENTORY_OWNER("inventory-owners", "InventoryOwner", "Inventory owners", "Setup", "bi-person-badge", true),
    STOCK_STATUS("stock-statuses", "StockStatus", "Stock statuses", "Setup", "bi-tags", true),
    INVENTORY_LOT("lots", "InventoryLot", "Lots", "Stock units", "bi-upc", false),
    HANDLING_UNIT("handling-units", "HandlingUnit", "Handling units (LPN)", "Stock units", "bi-box-seam", false);

    private final String path;
    private final String aggregate;
    private final String label;
    private final String group;
    private final String icon;
    private final boolean coded;

    MasterType(String path, String aggregate, String label, String group, String icon, boolean coded) {
        this.path = path;
        this.aggregate = aggregate;
        this.label = label;
        this.group = group;
        this.icon = icon;
        this.coded = coded;
    }

    public String path() { return path; }
    public String aggregate() { return aggregate; }
    public String label() { return label; }
    public String group() { return group; }
    public String icon() { return icon; }
    public boolean coded() { return coded; }

    /** Types the platform template holds (pseudo-tenant PLATFORM) and copies into every new tenant: the stock statuses. */
    public boolean templated() {
        return this == STOCK_STATUS;
    }

    public static Optional<MasterType> byPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
