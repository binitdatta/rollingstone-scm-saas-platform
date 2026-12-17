package com.rollingstone.scm.customer.catalog;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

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
 * Request bodies, one record per type. Bean validation checks shape (required, length, pattern); the handlers check
 * meaning (references, periods, decisions). Codes of other services travel as codes and are checked with their owner.
 */
public final class Requests {

    /** Upper-case letters and digits, then also '.', '_' or '-'; at most 64 characters. */
    public static final String CODE = "^[A-Z0-9][A-Z0-9._-]{0,63}$";
    static final String CODE_MESSAGE = "must be upper-case letters, digits, '.', '_' or '-' (at most 64)";
    static final String COUNTRY = "^[A-Z]{2}$";
    static final String COUNTRY_MESSAGE = "must be an ISO 3166 alpha-2 code such as US";
    static final String CURRENCY = "^[A-Z]{3}$";
    static final String CURRENCY_MESSAGE = "must be an ISO 4217 code such as USD";
    /** A customer's own codes (account numbers, channel ids, item codes) may be mixed case but never contain spaces. */
    public static final String EXTERNAL = "^[A-Za-z0-9][A-Za-z0-9._:/#-]{0,63}$";
    static final String EXTERNAL_MESSAGE = "must be letters, digits, '.', '_', ':', '/', '#' or '-' without spaces (at most 64)";

    private Requests() {
    }

    /** Fields every coded type has. */
    public interface Coded {
        String code();

        String name();

        String description();
    }

    public record SimpleRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description) implements Coded {
    }

    public record CustomerRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank String customerType,
            @NotBlank @Size(max = 200) String displayName,
            @Size(max = 200) String legalName,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String groupCode,
            @Size(max = 128) String externalPartyRef,
            @NotBlank @Pattern(regexp = CURRENCY, message = CURRENCY_MESSAGE) String defaultCurrency) {
    }

    public record CustomerAccountRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String customerCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String accountNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String sellingEntityCode,
            @NotBlank String accountType,
            @NotBlank @Pattern(regexp = CURRENCY, message = CURRENCY_MESSAGE) String currencyCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String paymentTermCode) {
    }

    public record CustomerAddressRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String customerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String addressCode,
            @NotBlank @Size(max = 200) String line1,
            @Size(max = 200) String line2,
            @NotBlank @Size(max = 200) String city,
            @Size(max = 64) String subdivision,
            @Size(max = 64) String postalCode,
            @NotBlank @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String countryCode,
            @DecimalMin("-90") @DecimalMax("90") @Digits(integer = 3, fraction = 6) BigDecimal latitude,
            @DecimalMin("-180") @DecimalMax("180") @Digits(integer = 3, fraction = 6) BigDecimal longitude) {
    }

    public record CustomerContactRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String customerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String contactCode,
            @NotBlank @Size(max = 200) String contactName,
            @Email @Size(max = 254) String email,
            @Pattern(regexp = "^\\+?[0-9 ()./-]{6,30}$", message = "must be a phone number such as +1 312 555 0100") String phone,
            @NotBlank String contactRole) {
    }

    public record AccountAddressRequest(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String accountNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String addressCode,
            @NotBlank String addressRole,
            Boolean isDefault) {
    }

    public record CustomerChannelRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String customerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String channelCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String channelCustomerCode,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record ServiceProfileRequest(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String accountNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String profileCode,
            @NotNull @Min(1) @Max(9) Integer priority,
            @NotNull @Min(0) @Max(90) Integer deliveryDays,
            Boolean partialShipAllowed,
            Boolean backorderAllowed,
            Boolean signatureRequired,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record DeliveryWindowRequest(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String accountNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String addressCode,
            @NotNull @Min(1) @Max(7) Integer weekday,
            @NotNull LocalTime startLocal,
            @NotNull LocalTime endLocal,
            @NotBlank @Size(max = 64) String timeZone) {
    }

    public record ShippingPreferenceRequest(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String accountNumber,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String serviceCode,
            Boolean shipComplete,
            @Size(max = 1000) String shippingInstruction) {
    }

    public record TaxProfileRequest(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String accountNumber,
            @NotBlank @Pattern(regexp = "^[A-Z]{2}(-[A-Z0-9]{1,3})?$", message = "must be a country (US) or subdivision (US-IL) code") String jurisdictionCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String taxClassCode,
            @Size(max = 64) String exemptionDocumentRef,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record CreditReviewRequest(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String accountNumber,
            @NotBlank String decision,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal approvedLimit,
            @Size(max = 1000) String reason) {
    }

    public record CustomerHoldRequest(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String accountNumber,
            @NotBlank String holdType,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode) {
    }

    public record ConsentRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String customerCode,
            @NotBlank String purposeCode,
            @NotBlank String decision,
            @NotBlank @Size(max = 64) String policyVersion,
            @Size(max = 64) String evidenceRef) {
    }

    public record PrivacyRequestRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String customerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String requestCode,
            @NotBlank String requestType,
            Instant receivedAt,
            Instant dueAt) {
    }

    public record ReturnPolicyRequest(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String accountNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String policyCode,
            @NotNull @Min(0) @Max(365) Integer returnDays,
            Boolean authorizationRequired,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record RelationshipRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String parentCustomerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String childCustomerCode,
            @NotBlank String relationshipType,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record ItemReferenceRequest(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String accountNumber,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String customerItemCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String customerUomCode) {
    }

    public record CustomerDocumentRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String customerCode,
            @NotBlank String documentType,
            @NotBlank @Size(max = 255) String objectRef,
            @NotBlank @Pattern(regexp = "^[0-9a-fA-F]{64}$", message = "must be the SHA-256 of the file as 64 hex characters") String contentSha256,
            LocalDate expiresOn) {
    }
}
