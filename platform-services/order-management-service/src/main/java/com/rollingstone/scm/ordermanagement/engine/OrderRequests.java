package com.rollingstone.scm.ordermanagement.engine;

import static com.rollingstone.scm.ordermanagement.catalog.Requests.CODE;
import static com.rollingstone.scm.ordermanagement.catalog.Requests.CODE_MESSAGE;
import static com.rollingstone.scm.ordermanagement.catalog.Requests.COUNTRY;
import static com.rollingstone.scm.ordermanagement.catalog.Requests.COUNTRY_MESSAGE;
import static com.rollingstone.scm.ordermanagement.catalog.Requests.EXTERNAL;
import static com.rollingstone.scm.ordermanagement.catalog.Requests.EXTERNAL_MESSAGE;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Request bodies of the order API. Codes are validated for shape here and against their owners in the services. */
public final class OrderRequests {

    /** Kinds of order (all follow the same flow; RUSH sorts first in the warehouse, SAMPLE has no price). */
    public static final List<String> ORDER_TYPES = List.of("STANDARD", "RUSH", "SAMPLE", "REPLACEMENT");
    public static final List<String> FULFILLMENT_METHODS = List.of("SHIP", "DELIVER", "PICKUP_IN_STORE", "SHIP_TO_STORE");
    public static final List<String> SERVICE_LEVELS = List.of("STANDARD", "EXPRESS", "NEXT_DAY", "SAME_DAY");
    public static final List<String> HOLD_TYPES = List.of("CREDIT", "FRAUD", "CUSTOMER", "MANUAL");

    private OrderRequests() {
    }

    /** An address as the customer gave it. */
    public record AddressBody(
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Size(max = 200) String line1,
            @Size(max = 200) String line2,
            @NotBlank @Size(max = 200) String city,
            @Size(max = 64) String subdivision,
            @Size(max = 64) String postalCode,
            @NotBlank @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String countryCode) {
    }

    /**
     * Lines that ship together. shipFromFacilityCode: where the stock is reserved (default: the channel's facility).
     * destinationFacilityCode: the store, for PICKUP_IN_STORE and SHIP_TO_STORE.
     */
    public record GroupBody(
            @NotNull @Min(1) @Max(99) Integer groupNumber,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String shipFromFacilityCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String fulfillmentMethod,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String serviceLevel,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String destinationFacilityCode,
            Instant requestedStart,
            Instant requestedEnd) {
    }

    /** One item, in the unit it is sold in (a package code or the base unit), at the price agreed with the customer. */
    public record LineBody(
            @Min(1) @Max(9999) Integer lineNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotNull @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String uomCode,
            @NotNull @DecimalMin(value = "0") @Digits(integer = 14, fraction = 6) BigDecimal unitPrice,
            @Min(1) @Max(99) Integer groupNumber) {
    }

    /**
     * A draft order (create, or replace while DRAFT with If-Match). orderNumber: given by the channel (a web order id)
     * or generated (SO-yymmdd-XXXXXX). customerAccountNumber: the account in customer-master-service. legalEntityCode:
     * who sells (enterprise-service), also the inventory owner of the stock reserved. Without deliveryGroups the order
     * has one group 1 shipping from the channel's facility.
     */
    public record OrderBody(
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String orderNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String channelCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String customerAccountNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String legalEntityCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String orderType,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "must be an ISO 4217 code such as USD") String currencyCode,
            @DecimalMin(value = "0") @Digits(integer = 14, fraction = 6) BigDecimal taxTotal,
            @DecimalMin(value = "0") @Digits(integer = 14, fraction = 6) BigDecimal freightTotal,
            @DecimalMin(value = "0") @Digits(integer = 14, fraction = 6) BigDecimal discountTotal,
            @Size(max = 1000) String comment,
            @NotNull @Valid AddressBody shipTo,
            @Valid AddressBody billTo,
            @Size(max = 20) List<@Valid GroupBody> deliveryGroups,
            @NotEmpty @Size(max = 200) List<@Valid LineBody> lines) {
    }

    /** A comment for a step (place, cancel a draft, close). */
    public record CommentBody(@Size(max = 1000) String comment) {
    }

    /**
     * Ask inventory again for the backorders: at their own facility, or at another one when shipFromFacilityCode is given.
     * lineNumbers: only these lines (default all short lines).
     */
    public record ReallocateBody(
            @Size(min = 1, max = 200) List<@NotNull @Min(1) Integer> lineNumbers,
            @Size(max = 64) @Pattern(regexp = CODE, message = CODE_MESSAGE) String shipFromFacilityCode,
            @Size(max = 1000) String comment) {
    }

    /** The day stock for the open backorders is expected (from today on). The order keeps waiting until then. */
    public record ExpectedSupplyBody(@NotNull LocalDate expectedOn, @Size(max = 1000) String comment) {
    }

    /** Cancel a whole order: a DRAFT, or everything open of a placed one. The comment is required. */
    public record CancelBody(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            @NotBlank @Size(max = 1000) String comment) {
    }

    /** Cancel (part of) a placed line. quantity: in the line's unit, default everything not yet shipped or released. */
    public record CancelLineBody(
            @NotNull @Min(1) Integer lineNumber,
            @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            @Size(max = 1000) String comment) {
    }

    /** Put an order on hold: CREDIT, FRAUD, CUSTOMER or MANUAL. One active hold per type. */
    public record HoldBody(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String holdType,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            @Size(max = 1000) String comment) {
    }
}
