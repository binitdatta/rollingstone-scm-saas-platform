package com.rollingstone.scm.purchaseorder.engine;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import com.rollingstone.scm.purchaseorder.catalog.Requests;

/**
 * Request bodies of the order commands. Bean validation checks shape; the services check meaning (codes with their
 * owners, quantities against the order, who may decide). Amounts are in the order's currency, quantities in the
 * line's purchase unit. Prices may be left out on sourced items: the supplier's contract price is used.
 */
public final class OrderRequests {

    private static final String CODE = Requests.CODE;
    private static final String CODE_MESSAGE = Requests.CODE_MESSAGE;

    private OrderRequests() {
    }

    /** An address printed on the order. role: SHIP_FROM, BILL_TO or SHIP_TO; code identifies it within the order. */
    public record AddressBody(
            @NotBlank String role,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String partyName,
            @NotBlank @Size(max = 200) String line1,
            @Size(max = 200) String line2,
            @NotBlank @Size(max = 200) String city,
            @Size(max = 64) String subdivision,
            @Size(max = 64) String postalCode,
            @NotBlank @Pattern(regexp = Requests.COUNTRY, message = Requests.COUNTRY_MESSAGE) String countryCode) {
    }

    /** A tax on a line. rate is a fraction: 0.0825 = 8.25 %. */
    public record TaxBody(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String taxCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String jurisdictionCode,
            @NotNull @DecimalMin("0") @DecimalMax("1") @Digits(integer = 1, fraction = 6) BigDecimal rate) {
    }

    /** Part of a line delivered to a facility on a day. */
    public record ScheduleBody(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotNull @Positive @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotNull LocalDate deliveryDate,
            LocalDate shipDate,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String shipToAddressCode) {
    }

    /**
     * One line. Either {@code schedules}, or {@code facilityCode} + {@code deliveryDate} for one delivery of the whole
     * quantity. {@code supplierSku} picks the supplier's sourced item (needed only when it sells the item in several
     * purchase units); {@code uomCode} defaults to its purchase unit. {@code unitPrice} defaults to the contract price.
     */
    public record LineBody(
            @Positive Integer lineNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @Size(max = 128) String supplierSku,
            @Size(max = 200) String description,
            @NotNull @Positive @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String uomCode,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal unitPrice,
            @DecimalMin("0") @Digits(integer = 14, fraction = 2) BigDecimal discountAmount,
            List<@Valid TaxBody> taxes,
            List<@Valid ScheduleBody> schedules,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            LocalDate deliveryDate) {
    }

    /** A charge on the order, or on one line when lineNumber is given. chargeType: FREIGHT, HANDLING, DUTY, OTHER. */
    public record ChargeBody(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String chargeCode,
            @NotBlank String chargeType,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 2) BigDecimal amount,
            @Positive Integer lineNumber) {
    }

    /** A whole order: create (POST) or replace a DRAFT (PUT). poNumber is generated when left out. */
    public record OrderBody(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String poNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String orderTypeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String organizationCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String legalEntityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierSiteCode,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "must be an ISO 4217 code such as USD") String currencyCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String paymentTermCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String incotermCode,
            LocalDate orderDate,
            @NotEmpty @Size(max = 200) List<@Valid LineBody> lines,
            @Size(max = 20) List<@Valid AddressBody> addresses,
            @Size(max = 50) List<@Valid ChargeBody> charges) {
    }

    /** A decision or step with an optional comment (approve, issue); reject, cancel and close need one. */
    public record CommentBody(@Size(max = 1000) String comment) {
    }

    /** The supplier's answer for one line. */
    public record AckLineBody(
            @NotNull @Positive Integer lineNumber,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal acceptedQty,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal rejectedQty,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal proposedUnitPrice,
            LocalDate proposedDeliveryDate,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode) {
    }

    /**
     * The supplier's acknowledgment of the issued revision (by e-mail, portal or EDI, entered by the buyer). status:
     * ACCEPTED (lines optional: everything), PARTIAL, REJECTED or CHANGE_PROPOSED.
     */
    public record AckBody(
            @NotBlank @Pattern(regexp = Requests.EXTERNAL, message = Requests.EXTERNAL_MESSAGE) String ackReference,
            @NotBlank String status,
            Instant receivedAt,
            @Size(max = 200) List<@Valid AckLineBody> lines) {
    }

    /** A change to an existing line: any of quantity, price, discount and delivery date. */
    public record ChangeLineBody(
            @NotNull @Positive Integer lineNumber,
            @Positive @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal unitPrice,
            @DecimalMin("0") @Digits(integer = 14, fraction = 2) BigDecimal discountAmount,
            LocalDate deliveryDate) {
    }

    /** A change of an approved or issued order: makes a new revision, which is approved (and issued) again. */
    public record ChangeBody(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            @Size(max = 1000) String comment,
            @Size(max = 200) List<@Valid ChangeLineBody> lines,
            @Size(max = 50) List<@Valid LineBody> addLines) {
    }

    /** Ask to cancel part of a line that the supplier already has. */
    public record CancellationBody(
            @NotNull @Positive Integer lineNumber,
            @NotNull @Positive @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode) {
    }

    /** holdType: QUALITY, FINANCE, SUPPLIER, COMPLIANCE or OTHER. */
    public record HoldBody(
            @NotBlank String holdType,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode) {
    }

    /**
     * What receiving reports for one order line. {@code receiptId} + {@code receiptLineRef} identify the report: sent
     * twice, it is counted once. movementType: RECEIPT (default), REVERSAL (undo a wrong receipt) or RETURN (sent
     * back to the supplier). Quantity in the line's purchase unit; damagedQty of it arrived damaged.
     */
    public record ReceiptBody(
            @NotNull UUID receiptId,
            @NotBlank @Pattern(regexp = Requests.EXTERNAL, message = Requests.EXTERNAL_MESSAGE) String receiptLineRef,
            @NotNull @Positive Integer lineNumber,
            @Positive Integer scheduleNumber,
            String movementType,
            @NotNull @Positive @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String uomCode,
            Instant occurredAt,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal damagedQty) {
    }

    /** resolution: INVESTIGATING, RESOLVED or WAIVED (a note is needed for the last two). */
    public record ResolveBody(@NotBlank String resolution, @Size(max = 1000) String note) {
    }
}
