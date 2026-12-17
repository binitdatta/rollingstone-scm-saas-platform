package com.rollingstone.scm.store.catalog;

import java.util.Arrays;
import java.util.Optional;

/**
 * The store data types this service owns. {@code path} is the REST collection (/api/v1/{path}), {@code aggregate}
 * the event aggregate type (RetailStoreApproved, ...). Coded types are addressed by code, the others by numeric id.
 */
public enum MasterType {
    STORE_FORMAT("store-formats", "StoreFormat", "Store formats", "Stores", "bi-shop-window", true),
    STORE_CLUSTER("store-clusters", "StoreCluster", "Store clusters", "Stores", "bi-diagram-3", true),
    STORE("stores", "RetailStore", "Stores", "Stores", "bi-shop", true),
    CLUSTER_MEMBER("store-cluster-members", "StoreClusterMember", "Cluster members", "Stores", "bi-collection", false),
    CONTACT("store-contacts", "StoreContact", "Contacts", "Stores", "bi-person-lines-fill", false),
    POS_MAPPING("store-pos-mappings", "StorePosMapping", "POS codes", "Stores", "bi-upc-scan", false),
    DEPARTMENT("store-departments", "StoreDepartment", "Departments", "Layout", "bi-grid-3x3-gap", false),
    STORAGE_AREA("store-storage-areas", "StoreStorageArea", "Storage areas", "Layout", "bi-bounding-box", false),
    SHELF("store-shelves", "StoreShelf", "Shelves", "Layout", "bi-bookshelf", false),
    OPERATING_WINDOW("store-operating-windows", "StoreOperatingWindow", "Opening hours", "Hours & supply", "bi-clock", false),
    CALENDAR_EXCEPTION("store-calendar-exceptions", "StoreCalendarException", "Calendar exceptions", "Hours & supply", "bi-calendar-x", false),
    RECEIVING_PROFILE("store-receiving-profiles", "StoreReceivingProfile", "Receiving limits", "Hours & supply", "bi-box-arrow-in-down", false),
    SUPPLY_SOURCE("store-supply-sources", "StoreSupplySource", "Supply sources", "Hours & supply", "bi-diagram-2", false),
    DELIVERY_SCHEDULE("store-delivery-schedules", "StoreDeliverySchedule", "Delivery schedules", "Hours & supply", "bi-truck", false),
    ASSORTMENT("store-assortments", "StoreAssortment", "Assortments", "Range & stock", "bi-list-check", false),
    ITEM_PROFILE("store-item-profiles", "StoreItemProfile", "Item stock levels", "Range & stock", "bi-sliders", false),
    ITEM_SHELF("store-item-shelves", "StoreItemShelf", "Shelf placements", "Range & stock", "bi-pin-map", false),
    FULFILLMENT_CAPABILITY("store-fulfillment-capabilities", "StoreFulfillmentCapability", "Fulfillment capabilities", "Fulfillment", "bi-bag-check", false),
    PICKUP_CONFIG("store-pickup-configurations", "StorePickupConfiguration", "Pickup setup", "Fulfillment", "bi-person-check", false),
    SERVICE_REGION("store-service-regions", "StoreServiceRegion", "Service regions", "Fulfillment", "bi-geo-alt", false);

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

    /**
     * Types the platform template holds (pseudo-tenant PLATFORM) and copies into every new tenant: the standard store
     * formats. A tenant's stores, clusters and everything configured per store never live in the template.
     */
    public boolean templated() {
        return this == STORE_FORMAT;
    }

    public static Optional<MasterType> byPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
