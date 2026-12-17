package com.rollingstone.scm.customer.catalog;

import java.util.Arrays;
import java.util.Optional;

/**
 * The customer data types this service owns. {@code path} is the REST collection (/api/v1/{path}), {@code aggregate}
 * the event aggregate type (CustomerApproved, ...). Coded types are addressed by code, the others by numeric id.
 */
public enum MasterType {

    CUSTOMER_GROUP("customer-groups", "CustomerGroup", "Customer groups", "Customers", "bi-tags", true),
    CUSTOMER("customers", "Customer", "Customers", "Customers", "bi-person-badge", true),
    CUSTOMER_ADDRESS("customer-addresses", "CustomerAddress", "Addresses", "Customers", "bi-geo-alt", false),
    CUSTOMER_CONTACT("customer-contacts", "CustomerContact", "Contacts", "Customers", "bi-person-lines-fill", false),
    CUSTOMER_RELATIONSHIP("customer-relationships", "CustomerRelationship", "Relationships (hierarchy)", "Customers", "bi-diagram-3", false),
    CUSTOMER_CHANNEL("customer-channels", "CustomerChannel", "Channel identities", "Customers", "bi-shop", false),
    CUSTOMER_DOCUMENT("customer-documents", "CustomerDocument", "Documents", "Customers", "bi-file-earmark-lock", false),
    CUSTOMER_ACCOUNT("customer-accounts", "CustomerAccount", "Accounts", "Accounts & credit", "bi-wallet2", false),
    ACCOUNT_ADDRESS("account-addresses", "AccountAddress", "Ship-to / bill-to", "Accounts & credit", "bi-signpost-split", false),
    CREDIT_REVIEW("customer-credit-reviews", "CustomerCreditReview", "Credit reviews", "Accounts & credit", "bi-clipboard-check", false),
    CUSTOMER_HOLD("customer-holds", "CustomerHold", "Holds", "Accounts & credit", "bi-sign-stop", false),
    TAX_PROFILE("customer-tax-profiles", "CustomerTaxProfile", "Tax profiles", "Accounts & credit", "bi-receipt", false),
    SERVICE_PROFILE("customer-service-profiles", "CustomerServiceProfile", "Service levels", "Service & delivery", "bi-speedometer2", false),
    DELIVERY_WINDOW("customer-delivery-windows", "CustomerDeliveryWindow", "Delivery windows", "Service & delivery", "bi-clock", false),
    SHIPPING_PREFERENCE("customer-shipping-preferences", "CustomerShippingPreference", "Shipping preferences", "Service & delivery", "bi-truck", false),
    RETURN_POLICY("customer-return-policies", "CustomerReturnPolicy", "Return policies", "Service & delivery", "bi-arrow-return-left", false),
    ITEM_REFERENCE("customer-item-references", "CustomerItemReference", "Customer item codes", "Service & delivery", "bi-upc", false),
    CONSENT("customer-consents", "CustomerConsent", "Consents", "Privacy", "bi-hand-thumbs-up", false),
    PRIVACY_REQUEST("customer-privacy-requests", "CustomerPrivacyRequest", "Privacy requests", "Privacy", "bi-incognito", false);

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
     * Types the platform template holds (pseudo-tenant PLATFORM) and copies into every new tenant: the customer
     * groups. A tenant's own customers, accounts and addresses never live in the template.
     */
    public boolean templated() {
        return this == CUSTOMER_GROUP;
    }

    public static Optional<MasterType> byPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
