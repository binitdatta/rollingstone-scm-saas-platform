package com.rollingstone.scm.item.catalog;

import java.util.Arrays;
import java.util.Optional;

/**
 * The item data types this service owns. {@code path} is the REST collection (/api/v1/{path}), {@code aggregate}
 * the event aggregate type (ItemApproved, ...). Coded types are addressed by code, the others by numeric id.
 */
public enum MasterType {

    MERCHANDISE_CATEGORY("merchandise-categories", "MerchandiseCategory", "Merchandise categories", "Merchandising", "bi-diagram-3", true),
    BRAND("brands", "Brand", "Brands", "Merchandising", "bi-award", true),
    PRODUCT("products", "Product", "Products", "Merchandising", "bi-collection", true),
    ASSORTMENT("assortments", "Assortment", "Assortments", "Merchandising", "bi-grid-3x3-gap", true),
    ASSORTMENT_ITEM("assortment-items", "AssortmentItem", "Assortment items", "Merchandising", "bi-ui-checks-grid", false),
    HANDLING_PROFILE("handling-profiles", "HandlingProfile", "Handling profiles", "Profiles", "bi-hand-index", true),
    TEMPERATURE_PROFILE("temperature-profiles", "TemperatureProfile", "Temperature profiles", "Profiles", "bi-thermometer-snow", true),
    HAZMAT_PROFILE("hazmat-profiles", "HazmatProfile", "Hazmat profiles", "Profiles", "bi-radioactive", true),
    ITEM("items", "Item", "Items", "Items", "bi-box-seam", true),
    ITEM_PACKAGING("item-packagings", "ItemPackaging", "Packaging levels", "Items", "bi-boxes", false),
    ITEM_BARCODE("item-barcodes", "ItemBarcode", "Barcodes", "Items", "bi-upc-scan", false),
    ITEM_VARIANT_ATTRIBUTE("item-variant-attributes", "ItemVariantAttribute", "Variant attributes", "Items", "bi-palette", false),
    ITEM_SUBSTITUTION("item-substitutions", "ItemSubstitution", "Substitutes", "Items", "bi-arrow-repeat", false),
    KIT_COMPONENT("kit-components", "KitComponent", "Kit components", "Items", "bi-puzzle", false),
    ITEM_FACILITY_PROFILE("item-facility-profiles", "ItemFacilityProfile", "Facility settings", "Operations & compliance", "bi-building-gear", false),
    ITEM_DOCUMENT("item-documents", "ItemDocument", "Documents", "Operations & compliance", "bi-file-earmark-check", false),
    ITEM_TRADE_CLASSIFICATION("item-trade-classifications", "ItemTradeClassification", "Trade classification", "Operations & compliance", "bi-globe", false);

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
     * Types the platform template holds (pseudo-tenant PLATFORM) and copies into every new tenant: the vocabularies.
     * A tenant's own catalog (categories, products, items ...) never lives in the template.
     */
    public boolean templated() {
        return this == HANDLING_PROFILE || this == TEMPERATURE_PROFILE || this == HAZMAT_PROFILE;
    }

    public static Optional<MasterType> byPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
