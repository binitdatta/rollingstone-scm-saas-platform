package com.rollingstone.scm.reference.catalog;

import java.util.Arrays;
import java.util.Optional;

/**
 * The reference data types this service owns. {@code path} is the REST collection (/api/v1/{path}), {@code aggregate}
 * the event aggregate type (CurrencyApproved, ...). Coded types are addressed by code, the others by numeric id.
 */
public enum RefType {

    COUNTRY("countries", "Country", "Countries", "Geography", "bi-globe2", true),
    SUBDIVISION("subdivisions", "Subdivision", "States & provinces", "Geography", "bi-map", true),
    TAX_CLASSIFICATION("tax-classifications", "TaxClassification", "Tax classifications", "Geography", "bi-receipt", true),
    LANGUAGE("languages", "Language", "Languages", "Geography", "bi-translate", true),
    CURRENCY("currencies", "Currency", "Currencies", "Finance", "bi-currency-exchange", true),
    EXCHANGE_RATE("exchange-rates", "ExchangeRate", "Exchange rates", "Finance", "bi-graph-up-arrow", false),
    PAYMENT_TERM("payment-terms", "PaymentTerm", "Payment terms", "Finance", "bi-calendar-check", true),
    INCOTERM("incoterms", "Incoterm", "Incoterms", "Finance", "bi-truck", true),
    UOM_DIMENSION("uom-dimensions", "UomDimension", "UoM dimensions", "Measurement", "bi-rulers", true),
    UNIT_OF_MEASURE("units-of-measure", "UnitOfMeasure", "Units of measure", "Measurement", "bi-box", true),
    UOM_CONVERSION("uom-conversions", "UomConversion", "UoM conversions", "Measurement", "bi-arrow-left-right", false),
    BUSINESS_CALENDAR("business-calendars", "BusinessCalendar", "Business calendars", "Operations", "bi-calendar3", true),
    REASON_CATEGORY("reason-categories", "ReasonCategory", "Reason categories", "Operations", "bi-folder2", true),
    REASON_CODE("reason-codes", "ReasonCode", "Reason codes", "Operations", "bi-chat-left-text", true),
    DOCUMENT_TYPE("document-types", "DocumentType", "Document types", "Operations", "bi-file-earmark-text", true);

    private final String path;
    private final String aggregate;
    private final String label;
    private final String group;
    private final String icon;
    private final boolean coded;

    RefType(String path, String aggregate, String label, String group, String icon, boolean coded) {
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

    public static Optional<RefType> byPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
