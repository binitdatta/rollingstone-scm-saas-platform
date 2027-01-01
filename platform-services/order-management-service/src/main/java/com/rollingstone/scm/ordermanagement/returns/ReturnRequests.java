package com.rollingstone.scm.ordermanagement.returns;

import static com.rollingstone.scm.ordermanagement.catalog.Requests.CODE;
import static com.rollingstone.scm.ordermanagement.catalog.Requests.CODE_MESSAGE;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Bodies of the returns API. The pages build the same bodies, so both are checked by the same rules. */
public final class ReturnRequests {

    /** Why goods come back -> true when the seller is at fault (freight refunded, no restocking fee). */
    public static final Map<String, Boolean> REASONS = reasons();
    public static final List<String> GRADES = List.of("A", "B", "C", "D");
    /** Grades good enough to be sold as new again. */
    public static final Set<String> SELLABLE_GRADES = Set.of("A", "B");
    public static final List<String> DISPOSAL_METHODS = List.of("RECYCLE", "DESTROY", "DONATE");

    private ReturnRequests() {
    }

    private static Map<String, Boolean> reasons() {
        Map<String, Boolean> m = new java.util.LinkedHashMap<>();
        for (String r : List.of("DAMAGED", "DEFECTIVE", "WRONG_ITEM", "LATE")) {
            m.put(r, true);
        }
        for (String r : List.of("NO_LONGER_NEEDED", "ORDERED_TOO_MANY", "NOT_AS_EXPECTED", "REFUSED")) {
            m.put(r, false);
        }
        return java.util.Collections.unmodifiableMap(m);
    }

    /** One order line coming back. {@code uomCode}: the item's base unit (default) or the unit it was ordered in. */
    public record LineBody(
            @NotNull Integer orderLineNumber,
            @NotNull @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String uomCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String reasonCode,
            @Size(max = 1000) String comment) {
    }

    /** Ask for a return. {@code facilityCode}: where the goods will arrive; default the facility they shipped from. */
    public record ReturnBody(
            @NotBlank @Size(max = 64) String orderNumber,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @Size(max = 100) String trackingNumber,
            @Size(max = 1000) String comment,
            @NotEmpty @Size(max = 100) List<@NotNull @Valid LineBody> lines) {
    }

    /** The parcel on its way back. */
    public record TransportBody(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Size(max = 100) String trackingNumber) {
    }

    /** What arrived of one return line, in the item's base unit, and where it was put down. */
    public record ReceivedLine(
            @NotNull Integer lineNumber,
            @NotNull @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String locationCode,
            @Size(max = 64) String lotCode,
            @Size(max = 1000) List<@NotBlank @Size(max = 200) String> serialNumbers) {
    }

    public record ReceiveBody(@NotEmpty @Size(max = 100) List<@NotNull @Valid ReceivedLine> lines) {
    }

    /** Put an arrival inventory refused right: another location, lot or serial numbers. */
    public record CorrectBody(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String locationCode,
            @Size(max = 64) String lotCode,
            @Size(max = 1000) List<@NotBlank @Size(max = 200) String> serialNumbers) {
    }

    /** Grade returned goods and say what happens to them. {@code disposalMethod} only (and always) for SCRAP. */
    public record GradeBody(
            @NotNull Long receiptLineId,
            @NotNull @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal quantity,
            @NotBlank @Size(max = 1) String grade,
            @NotBlank @Size(max = 64) String disposition,
            @Size(max = 64) String disposalMethod,
            @Size(max = 255) String evidence,
            @Size(max = 1000) List<@NotBlank @Size(max = 200) String> serialNumbers,
            @Size(max = 1000) String comment) {
    }

    /** Decide again about goods whose disposition inventory refused. */
    public record ChangeDispositionBody(
            @NotBlank @Size(max = 64) String disposition,
            @Size(max = 64) String disposalMethod,
            @Size(max = 255) String evidence) {
    }

    /** Approve a refund; a lower {@code amount} needs a comment. */
    public record RefundBody(
            @DecimalMin(value = "0.000001") @Digits(integer = 14, fraction = 6) BigDecimal amount,
            @Size(max = 1000) String comment) {
    }

    /** A step that must say why (reject, cancel, close short). */
    public record ReasonBody(@NotBlank @Size(max = 1000) String comment) {
    }
}
