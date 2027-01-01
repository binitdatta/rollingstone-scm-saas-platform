package com.rollingstone.scm.ordermanagement.catalog;

import java.util.Arrays;
import java.util.Optional;

/**
 * The setup records of order management that are kept like master data (list, create, edit, life cycle, history).
 * Orders themselves are not here: they change only through order commands (place, hold, cancel, release, ship ...).
 * {@code path} is the REST collection (/api/v1/{path}), {@code aggregate} the event aggregate type. Coded types are
 * addressed by code, the others by numeric id.
 */
public enum MasterType {
    SALES_CHANNEL("sales-channels", "SalesChannel", "Sales channels", "Setup", "bi-shop", true),
    RETURN_POLICY("return-policies", "ReturnPolicy", "Return policies", "Setup", "bi-arrow-return-left", true);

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

    /** Types the platform template holds (pseudo-tenant PLATFORM) and copies into every new tenant: channels and return policies. */
    public boolean templated() {
        return this == SALES_CHANNEL || this == RETURN_POLICY;
    }

    public static Optional<MasterType> byPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
