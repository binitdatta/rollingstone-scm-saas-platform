package com.rollingstone.scm.purchaseorder.catalog;

import java.util.Arrays;
import java.util.Optional;

/**
 * The setup records of purchasing that are kept like master data (list, create, edit, life cycle, history). Orders
 * themselves are not here: they change only through order commands (submit, approve, issue, receive ...).
 * {@code path} is the REST collection (/api/v1/{path}), {@code aggregate} the event aggregate type. Coded types are
 * addressed by code, the others by numeric id.
 */
public enum MasterType {
    PURCHASE_ORDER_TYPE("purchase-order-types", "PurchaseOrderType", "Purchase order types", "Setup", "bi-ui-checks", true);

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

    /** Types the platform template holds (pseudo-tenant PLATFORM) and copies into every new tenant: the order types. */
    public boolean templated() {
        return this == PURCHASE_ORDER_TYPE;
    }

    public static Optional<MasterType> byPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
