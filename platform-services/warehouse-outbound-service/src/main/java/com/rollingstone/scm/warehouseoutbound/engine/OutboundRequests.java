package com.rollingstone.scm.warehouseoutbound.engine;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import static com.rollingstone.scm.warehouseoutbound.catalog.Requests.CODE;
import static com.rollingstone.scm.warehouseoutbound.catalog.Requests.CODE_MESSAGE;
import static com.rollingstone.scm.warehouseoutbound.catalog.Requests.EXTERNAL;
import static com.rollingstone.scm.warehouseoutbound.catalog.Requests.EXTERNAL_MESSAGE;

/**
 * Request bodies of the warehouse commands. Quantities are in the item's base unit (the unit inventory counts and the
 * pick lines show). Bean validation checks shape; the services check meaning (status, quantities left, holds).
 */
public final class OutboundRequests {

    /** Hold types a warehouse puts on an outbound order. */
    public static final List<String> HOLD_TYPES = List.of("MANUAL", "QUALITY", "CUSTOMER", "CARRIER", "INVENTORY");
    /** Why a picker could not pick: not there, damaged, failed a quality look, another item in the slot, or something else. */
    public static final List<String> SHORT_REASONS = List.of("NOT_FOUND", "DAMAGED", "QUALITY", "WRONG_ITEM", "OTHER");

    private OutboundRequests() {
    }

    /** Free text kept with a status change. */
    public record CommentBody(@Size(max = 1000) String comment) {
    }

    /** Put an outbound order on hold: one ACTIVE hold per type. */
    public record HoldBody(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String holdType,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            @Size(max = 1000) String comment) {
    }

    /** Cancel (part of) a line that is not released to picking yet. quantity: base unit, empty = everything still open. */
    public record CancelLineBody(
            @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            @Size(max = 1000) String comment) {
    }

    /** Cancel everything still open on an outbound order that is not released to picking yet. */
    public record CancelBody(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            @Size(max = 1000) String comment) {
    }

    /** Take pick work: yourself (worker empty), or, for a supervisor, give it to someone (their Keycloak username). */
    public record ClaimBody(@Size(max = 255) @Pattern(regexp = "^[A-Za-z0-9._@-]{1,255}$", message = "must be a username") String worker) {
    }

    /**
     * Picked {@code quantity} of a pick line into the container scanned (a tote barcode: the first scan opens it for this
     * pick run). lotCode / lpn, when given, must match what the pick line says (the scan of the lot or pallet label).
     * serialNumbers: one per unit when the pick line says serialRequired, none otherwise.
     */
    public record ConfirmBody(
            @NotNull Long pickLineId,
            @NotNull @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String containerBarcode,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lotCode,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lpn,
            @Size(max = 1000) List<@NotBlank @Size(max = 200) String> serialNumbers) {
    }

    /** The units really in the tote, for a pick inventory refused. One serial number per unit. */
    public record SerialsBody(@NotNull @Size(min = 1, max = 1000) List<@NotBlank @Size(max = 200) String> serialNumbers) {
    }

    /** Not there: {@code quantity} (empty = everything still open on the line) of a pick line is short, and why. */
    public record ShortBody(
            @NotNull Long pickLineId,
            @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            @Size(max = 1000) String comment) {
    }

    /** Put a container down at a staging location (barcode); empty = the pick strategy's staging location. */
    public record HandoffBody(@Pattern(regexp = CODE, message = CODE_MESSAGE) String location) {
    }
}
