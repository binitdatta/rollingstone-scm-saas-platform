package com.rollingstone.scm.supplier.catalog;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request bodies for create (POST) and update (PUT) of each supplier data type. The same record serves both: on update
 * {@code code} may be omitted (it can never change). Suppliers are referenced by CODE ({@code supplierCode}), their
 * sites by {@code siteCode}, sourced items by the supplier's own {@code supplierSku}, contracts by number and revision.
 * Codes owned by other services are checked there: countries, currencies, units, payment terms and incoterms with
 * reference-data-service, legal entities and facilities with enterprise-service, items with item-service.
 */
public final class Requests {

    /** Upper-case letters and digits, then also '.', '_' or '-'; at most 64 characters. */
    public static final String CODE = "^[A-Z0-9][A-Z0-9._-]{0,63}$";
    static final String CODE_MESSAGE = "must be upper-case letters, digits, '.', '_' or '-' (at most 64)";
    static final String COUNTRY = "^[A-Z]{2}$";
    static final String COUNTRY_MESSAGE = "must be an ISO 3166 alpha-2 code such as US";

    private Requests() {
    }

    /** Fields every coded type has. */
    public interface Coded {
        String code();

        String name();

        String description();
    }

    /** Supplier categories: code, name and description only. */
    public record SimpleRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description) implements Coded {
    }

    public record SupplierRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String categoryCode,
            @NotBlank @Size(max = 255) String legalName,
            @NotBlank @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String registrationCountry,
            @Size(max = 100) String registrationNumber,
            @Size(max = 255) String taxIdentifierRef) implements Coded {
    }

    public record SupplierSiteRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Pattern(regexp = "^(MANUFACTURING|WAREHOUSE|OFFICE|OTHER)$", message = "must be MANUFACTURING, WAREHOUSE, OFFICE or OTHER") String siteType,
            @NotBlank @Size(max = 64) String timeZone) {
    }

    public record SupplierAddressRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String siteCode,
            @NotBlank String addressType,
            @NotBlank @Size(max = 255) String line1,
            @Size(max = 255) String line2,
            @NotBlank @Size(max = 100) String city,
            @Size(max = 100) String subdivision,
            @Size(max = 32) String postalCode,
            @NotBlank @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String countryCode) {
    }

    public record SupplierContactRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String siteCode,
            @NotBlank String contactRole,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 254) @Email String email,
            @Size(max = 40) @Pattern(regexp = "^\\+?[0-9 ()-]{5,39}$", message = "must be a phone number (digits, spaces, '+', '(', ')', '-')") String phone) {
    }

    public record SupplierBankReferenceRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank @Size(max = 255) @Pattern(regexp = "^[a-z0-9-]+:[A-Za-z0-9_-]{6,200}$", message = "must be the payment provider's token as provider:token, e.g. payhub:ba_7Qk2Lm9X") String paymentProviderRef,
            @NotBlank @Size(max = 32) String maskedAccount,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "must be an ISO 4217 code such as USD") String currencyCode) {
    }

    public record SupplierCertificationRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank String certificateType,
            @NotBlank @Size(max = 128) String certificateNumber,
            @NotBlank @Size(max = 200) String issuer,
            @NotNull LocalDate issuedOn,
            LocalDate expiresOn,
            @NotBlank @Size(max = 512) @Pattern(regexp = "^[A-Za-z0-9!_.*'()/-]+$", message = "must be an object storage key (letters, digits and !_.*'()/- only)") String documentRef) {
    }

    public record SupplierContractRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String contractNumber,
            @Min(1) @Max(9999) Integer revision,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String legalEntityCode,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "must be an ISO 4217 code such as USD") String currencyCode,
            @NotNull LocalDate validFrom,
            LocalDate validTo,
            @Size(max = 512) @Pattern(regexp = "^[A-Za-z0-9!_.*'()/-]+$", message = "must be an object storage key (letters, digits and !_.*'()/- only)") String documentRef) {
    }

    public record SupplierItemRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotBlank @Size(max = 128) @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9 ._-]{0,127}$", message = "must be the supplier's part number (letters, digits, ' ', '.', '_', '-')") String supplierSku,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String purchaseUomCode,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal baseUnitsPerPurchaseUom,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal minimumOrderQty,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal orderMultiple) {
    }

    /** Addresses one sourced item at one supplier site (lead times, lanes and capacity hang on it). */
    public record SupplierItemSiteRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank String supplierSku,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String siteCode,
            @NotBlank @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String originCountry,
            @NotNull @Min(0) @Max(730) Integer productionLeadDays,
            @Min(0) @Max(365) Integer handlingLeadDays) {
    }

    public record SupplierLaneRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank String supplierSku,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String siteCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String destinationFacilityCode,
            @NotNull @Min(0) @Max(365) Integer transitDays,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "must be an Incoterms 2020 code such as FOB") String incotermCode) {
    }

    public record SupplierCapacityRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank String supplierSku,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String siteCode,
            @NotNull LocalDate periodStart,
            @NotNull LocalDate periodEnd,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal availableQuantity,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal committedQuantity) {
    }

    public record SupplierItemPriceRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank String supplierSku,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String contractNumber,
            @NotNull @Min(1) Integer contractRevision,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal minimumQuantity,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal unitPrice,
            @NotNull Instant validFrom,
            Instant validTo) {
    }

    public record SupplierPaymentTermRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String legalEntityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String paymentTermCode,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "must be an ISO 4217 code such as USD") String currencyCode) {
    }

    public record SupplierRiskAssessmentRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            Instant assessedAt,
            @NotBlank @Pattern(regexp = "^(LOW|MEDIUM|HIGH|CRITICAL)$", message = "must be LOW, MEDIUM, HIGH or CRITICAL") String riskLevel,
            @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal score,
            @Size(max = 10000) String findings) {
    }

    /** A qualification request: the supplier it is for. The decision is the approver's approve or reject. */
    public record SupplierQualificationRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode) {
    }

    public record SupplierIntegrationProfileRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank @Pattern(regexp = "^(EDI|API|SFTP|PORTAL)$", message = "must be EDI, API, SFTP or PORTAL") String channel,
            @NotBlank @Size(max = 128) String partnerIdentifier,
            @Size(max = 255) String endpointConfigRef,
            @Size(max = 255) String credentialSecretRef) {
    }
}
