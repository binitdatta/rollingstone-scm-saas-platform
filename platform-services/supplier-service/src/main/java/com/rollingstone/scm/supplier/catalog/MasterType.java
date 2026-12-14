package com.rollingstone.scm.supplier.catalog;

import java.util.Arrays;
import java.util.Optional;

/**
 * The supplier data types this service owns. {@code path} is the REST collection (/api/v1/{path}), {@code aggregate}
 * the event aggregate type (SupplierApproved, ...). Coded types are addressed by code, the others by numeric id.
 */
public enum MasterType {

    SUPPLIER_CATEGORY("supplier-categories", "SupplierCategory", "Supplier categories", "Suppliers", "bi-tags", true),
    SUPPLIER("suppliers", "Supplier", "Suppliers", "Suppliers", "bi-building", true),
    SUPPLIER_SITE("supplier-sites", "SupplierSite", "Sites", "Suppliers", "bi-buildings", false),
    SUPPLIER_ADDRESS("supplier-addresses", "SupplierAddress", "Addresses", "Suppliers", "bi-geo-alt", false),
    SUPPLIER_CONTACT("supplier-contacts", "SupplierContact", "Contacts", "Suppliers", "bi-person-lines-fill", false),
    SUPPLIER_QUALIFICATION("supplier-qualifications", "SupplierQualification", "Qualifications", "Compliance & risk", "bi-patch-check", false),
    SUPPLIER_CERTIFICATION("supplier-certifications", "SupplierCertification", "Certifications", "Compliance & risk", "bi-award", false),
    SUPPLIER_RISK_ASSESSMENT("supplier-risk-assessments", "SupplierRiskAssessment", "Risk assessments", "Compliance & risk", "bi-shield-exclamation", false),
    SUPPLIER_CONTRACT("supplier-contracts", "SupplierContract", "Contracts", "Commercial", "bi-file-earmark-text", false),
    SUPPLIER_PAYMENT_TERM("supplier-payment-terms", "SupplierPaymentTerm", "Payment terms", "Commercial", "bi-calendar-check", false),
    SUPPLIER_BANK_REFERENCE("supplier-bank-references", "SupplierBankReference", "Bank details", "Commercial", "bi-bank", false),
    SUPPLIER_INTEGRATION_PROFILE("supplier-integration-profiles", "SupplierIntegrationProfile", "Integration (EDI / API)", "Commercial", "bi-plug", false),
    SUPPLIER_ITEM("supplier-items", "SupplierItem", "Sourced items", "Sourcing", "bi-box-seam", false),
    SUPPLIER_ITEM_SITE("supplier-item-sites", "SupplierItemSite", "Item sites & lead times", "Sourcing", "bi-hourglass-split", false),
    SUPPLIER_LANE("supplier-lanes", "SupplierLane", "Lanes to our facilities", "Sourcing", "bi-truck", false),
    SUPPLIER_CAPACITY("supplier-capacities", "SupplierCapacity", "Capacity", "Sourcing", "bi-speedometer2", false),
    SUPPLIER_ITEM_PRICE("supplier-item-prices", "SupplierItemPrice", "Prices & quantity breaks", "Sourcing", "bi-currency-exchange", false);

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
     * Types the platform template holds (pseudo-tenant PLATFORM) and copies into every new tenant: the supplier
     * categories. A tenant's own suppliers, contracts and prices never live in the template.
     */
    public boolean templated() {
        return this == SUPPLIER_CATEGORY;
    }

    public static Optional<MasterType> byPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
