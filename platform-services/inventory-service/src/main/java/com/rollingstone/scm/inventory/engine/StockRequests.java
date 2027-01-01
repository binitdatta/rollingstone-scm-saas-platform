package com.rollingstone.scm.inventory.engine;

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
import jakarta.validation.constraints.Size;

import static com.rollingstone.scm.inventory.catalog.Requests.CODE;
import static com.rollingstone.scm.inventory.catalog.Requests.CODE_MESSAGE;
import static com.rollingstone.scm.inventory.catalog.Requests.COUNTRY;
import static com.rollingstone.scm.inventory.catalog.Requests.COUNTRY_MESSAGE;
import static com.rollingstone.scm.inventory.catalog.Requests.EXTERNAL;
import static com.rollingstone.scm.inventory.catalog.Requests.EXTERNAL_MESSAGE;

/**
 * Bodies of the stock commands. Quantities are in the item's base unit (item-service: baseUomCode), positive, at
 * most 14 digits before and 6 after the decimal point - the precision of the ledger.
 */
public final class StockRequests {

    private StockRequests() {
    }

    /** Goods arrive: put them on stock at a location (optionally on a pallet), in a lot, with serial numbers. */
    public record ReceiptRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String ownerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String locationCode,
            @NotNull @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String uom,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lotCode,
            LocalDate manufacturedOn,
            LocalDate expiresOn,
            @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String originCountry,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lpn,
            String huType,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String statusCode,
            @Size(max = 1000) List<@NotBlank @Size(max = 200) String> serialNumbers,
            @Size(max = 200) String reference,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode) {
    }

    /** Move free stock of a balance to another location (and optionally onto a unit). {@code confirm}: move it now. */
    public record MoveRequest(
            @NotNull Long balanceId,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String toLocationCode,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String toLpn,
            @NotNull @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @Size(max = 64) String taskRef,
            Boolean confirm,
            @Size(max = 1000) List<@NotBlank @Size(max = 200) String> serialNumbers) {
    }

    /** The scan at the destination: how much arrived (default: everything still open). */
    public record ConfirmRequest(
            @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @Size(max = 1000) List<@NotBlank @Size(max = 200) String> serialNumbers) {
    }

    /** Move a whole handling unit (and the units on it) with all its stock. */
    public record MoveUnitRequest(@NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String toLocationCode) {
    }

    /** Reserve stock for a demand line. {@code allocationKey} is the demand's own idempotent key. */
    public record AllocationRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String ownerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotNull @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank String demandType,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String demandRef,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String demandLineRef,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String allocationKey,
            Boolean allowPartial,
            Instant expiresAt,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lotCode) {
    }

    /** Picked and shipped: take reserved stock off hand. Default: everything still reserved. */
    public record IssueRequest(
            @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            Long balanceId,
            @Size(max = 1000) List<@NotBlank @Size(max = 200) String> serialNumbers) {
    }

    /**
     * Give reserved stock back (order cancelled or shorted). Default: everything still reserved. With balanceId only
     * what is reserved on that balance (a short pick at one location must not free stock reserved elsewhere).
     */
    public record ReleaseRequest(
            @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            Long balanceId) {
    }

    /** Block part of a balance. Default quantity: everything available. */
    public record HoldRequest(
            @NotNull Long balanceId,
            @NotBlank String holdType,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            Instant expiresAt) {
    }

    /** Release (part of) a hold. Default quantity: what is still held. */
    public record HoldReleaseRequest(
            @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode) {
    }

    /** Re-grade free stock of a balance into another status (AVAILABLE -> DAMAGED, QC_HOLD -> AVAILABLE ...). */
    public record StatusChangeRequest(
            @NotNull Long balanceId,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String toStatusCode,
            @NotNull @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            @Size(max = 1000) List<@NotBlank @Size(max = 200) String> serialNumbers) {
    }

    /** Take returned goods that cannot be used any more off hand (order-management-service only). */
    public record ScrapReturnedRequest(
            @NotNull Long balanceId,
            @NotNull @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @Size(max = 1000) List<@NotBlank @Size(max = 200) String> serialNumbers,
            @Size(max = 200) String reference) {
    }

    /** Ask for a correction of on hand; it happens when someone else approves it. */
    public record AdjustmentRequestBody(
            @NotNull Long balanceId,
            @NotNull @Digits(integer = 14, fraction = 6) BigDecimal quantityDelta,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode) {
    }

    /** Approve or reject a pending record; a comment is required to reject. */
    public record DecisionRequest(@Size(max = 1000) String comment) {
    }

    public record CountPlanRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank String countType,
            Instant scheduledAt,
            @NotEmpty @Size(max = 500) List<@NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String> locationCodes,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode) {
    }

    /** What a counter found at the task's location: one owner/item (lot, status, unit) and how many. */
    public record ObservationRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String ownerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lotCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String statusCode,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lpn,
            @NotNull @DecimalMin(value = "0") @Digits(integer = 14, fraction = 6) BigDecimal quantity) {
    }

    public record RecallRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String ownerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lotCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode) {
    }

    /** SCRAP or RETURN_TO_SUPPLIER take the held units off hand; KEEP_HELD leaves them held (e.g. awaiting collection). */
    public record RecallCloseRequest(@NotBlank String disposition, @Size(max = 1000) String comment) {
    }

    public record ReverseRequest(@NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode) {
    }

    public record SnapshotRequest(@NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode) {
    }

    public record ReconciliationLine(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String ownerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotNull @DecimalMin(value = "0") @Digits(integer = 14, fraction = 6) BigDecimal quantity) {
    }

    /** Another system's on-hand per owner and item in a facility, to compare with ours. */
    public record ReconciliationRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String sourceSystem,
            @NotNull @Size(max = 5000) List<@Valid ReconciliationLine> lines) {
    }
}
