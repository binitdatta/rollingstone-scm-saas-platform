package com.rollingstone.scm.inbound.engine;

import static com.rollingstone.scm.inbound.catalog.Requests.CODE;
import static com.rollingstone.scm.inbound.catalog.Requests.CODE_MESSAGE;
import static com.rollingstone.scm.inbound.catalog.Requests.COUNTRY;
import static com.rollingstone.scm.inbound.catalog.Requests.COUNTRY_MESSAGE;
import static com.rollingstone.scm.inbound.catalog.Requests.EXTERNAL;
import static com.rollingstone.scm.inbound.catalog.Requests.EXTERNAL_MESSAGE;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** Request bodies of the inbound API. Codes are validated for shape here and against their owners in the services. */
public final class InboundRequests {

    private InboundRequests() {
    }

    /**
     * An advance shipping notice as a supplier (or a buyer keying it for them) sends it. Every line names the purchase
     * order line it ships; all orders must be from {@code supplierCode} and deliver to {@code facilityCode}.
     * transportMode: TRUCK, LTL, PARCEL, OCEAN, AIR or RAIL.
     */
    public record AsnBody(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String asnNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String supplierSiteCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String shipmentReference,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String transportMode,
            Instant shippedAt,
            Instant expectedArrival,
            @NotEmpty @Size(max = 200) List<@Valid @NotNull AsnLineBody> lines,
            @Size(max = 200) List<@Valid @NotNull PackageBody> packages) {
    }

    /** One shipped item: which order line (and delivery) it ships, how much, in the order line's unit. */
    public record AsnLineBody(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String poNumber,
            @NotNull @Positive Integer poLineNumber,
            @Positive Integer scheduleNumber,
            @NotNull @Positive @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String uomCode,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lotCode,
            LocalDate expiryDate,
            @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String originCountry) {
    }

    /** A package (pallet, case) of the shipment; contents name ASN lines by their position (1, 2 ...). */
    public record PackageBody(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String packageCode,
            @Pattern(regexp = "^[0-9]{18}$", message = "must be an 18-digit SSCC") String sscc,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String packageType,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String parentPackageCode,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal grossWeight,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String weightUom,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal volume,
            @Size(max = 200) List<@Valid @NotNull PackContent> contents) {
    }

    public record PackContent(@NotNull @Positive Integer lineNumber, @NotNull @Positive @Digits(integer = 14, fraction = 6) BigDecimal quantity) {
    }

    /** Why (cancel an ASN, close short). */
    public record ReasonBody(@NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode, @Size(max = 1000) String comment) {
    }

    /**
     * What the facility expects: from an ASN ({@code asnNumber}) or straight from a purchase order's open deliveries
     * to {@code facilityCode} ({@code poNumber}). orderTypeCode defaults to STANDARD.
     */
    public record InboundOrderBody(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String orderTypeCode,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String asnNumber,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String poNumber,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String inboundNumber,
            Instant expectedAt) {
    }

    /** Start unloading at a dock. */
    public record OpenReceiptBody(@Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String dockCode) {
    }

    /**
     * What was counted for one inbound order line: {@code quantity} in the line's unit, of which {@code rejectedQty}
     * is refused (damaged); the rest goes onto stock at {@code receivingLocationCode} (on {@code lpn}, if given).
     */
    public record ReceiptLineBody(
            @NotNull @Positive Integer orderLineNumber,
            @NotNull @Positive @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal rejectedQty,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String receivingLocationCode,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lotCode,
            LocalDate expiresOn,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lpn,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String asnPackageCode) {
    }

    /** A comment for a decision (confirm, cancel, close). */
    public record CommentBody(@Size(max = 1000) String comment) {
    }

    /** The scan at the destination of a putaway task: where it went and how much (default: everything still open). */
    public record PutawayBody(
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String toLocationCode,
            @Positive @Digits(integer = 14, fraction = 6) BigDecimal quantity) {
    }

    /** resolution: INVESTIGATING, RESOLVED or WAIVED (a note is needed for the last two). */
    public record ResolveBody(@NotBlank String resolution,
                              @Pattern(regexp = CODE, message = CODE_MESSAGE) String resolutionCode,
                              @Size(max = 1000) String note) {
    }
}
