package com.rollingstone.scm.store.catalog;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;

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
 * meaning (references, periods, overlaps, capacities). Codes of other services travel as codes and are checked with
 * their owner.
 */
public final class Requests {

    /** Upper-case letters and digits, then also '.', '_' or '-'; at most 64 characters. */
    public static final String CODE = "^[A-Z0-9][A-Z0-9._-]{0,63}$";
    static final String CODE_MESSAGE = "must be upper-case letters, digits, '.', '_' or '-' (at most 64)";
    static final String COUNTRY = "^[A-Z]{2}$";
    static final String COUNTRY_MESSAGE = "must be an ISO 3166 alpha-2 code such as US";
    /** Codes other systems issue (a POS store number) may be mixed case but never contain spaces. */
    public static final String EXTERNAL = "^[A-Za-z0-9][A-Za-z0-9._:/#-]{0,63}$";
    static final String EXTERNAL_MESSAGE = "must be letters, digits, '.', '_', ':', '/', '#' or '-' without spaces (at most 64)";
    /** The start of a postal code without spaces: 606, 0703, LS, M1. */
    static final String POSTAL_PREFIX = "^[A-Za-z0-9]{1,10}$";
    static final String POSTAL_PREFIX_MESSAGE = "must be 1-10 letters or digits without spaces, e.g. 606 or M4";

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

    public record ClusterRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank String clusterType) implements Coded {
    }

    public record StoreRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String organizationCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String formatCode,
            @Size(max = 64) String timeZone,
            LocalDate openingDate,
            LocalDate closingDate,
            @NotBlank String storeStatus) {
    }

    public record ClusterMemberRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String clusterCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record ContactRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank String contactRole,
            @NotBlank @Size(max = 200) String contactName,
            @Email @Size(max = 254) String email,
            @Size(max = 64) @Pattern(regexp = "^[+0-9 ()./-]{5,64}$", message = "must be a phone number: digits, spaces, + ( ) . / -") String phone) {
    }

    public record PosMappingRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String sourceSystem,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String externalStoreCode) {
    }

    public record DepartmentRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @NotNull @Min(1) @Max(9999) Integer sequenceNo) {
    }

    public record StorageAreaRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank String areaType,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal maxCube,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal maxWeight,
            @Min(0) @Max(100000) Integer palletPositions) {
    }

    public record ShelfRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String areaCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String departmentCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String shelfCode,
            @NotNull @Min(1) @Max(1000000) Integer capacityEach) {
    }

    public record OperatingWindowRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotNull @Min(1) @Max(7) Integer weekday,
            @NotNull LocalTime opensAt,
            @NotNull LocalTime closesAt,
            @NotBlank String windowType) {
    }

    public record CalendarExceptionRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotNull LocalDate exceptionDate,
            @NotBlank String windowType,
            @NotNull Boolean closed,
            LocalTime opensAt,
            LocalTime closesAt) {
    }

    public record ReceivingProfileRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotNull @Min(1) @Max(1000) Integer maxPalletsPerDelivery,
            @NotNull @Min(1) @Max(100000) Integer maxCasesPerDelivery,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 4, fraction = 2) BigDecimal maxTrailerLengthFt,
            @NotNull Boolean dockAvailable,
            @NotNull Boolean liftgateRequired,
            @NotNull Boolean appointmentRequired) {
    }

    public record SupplySourceRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String sourceFacilityCode,
            @NotNull @Min(1) @Max(99) Integer priority,
            @NotNull @Min(0) @Max(365) Integer leadTimeDays,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record DeliveryScheduleRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String sourceFacilityCode,
            @NotNull @Min(1) @Max(7) Integer weekday,
            @NotNull LocalTime windowStart,
            @NotNull LocalTime windowEnd,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String routeCode,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record AssortmentRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String assortmentCode,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record ItemProfileRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal minStock,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal maxStock,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal presentationStock,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal reorderPoint,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal orderMultiple,
            @NotNull Boolean caseOnly,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record ItemShelfRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String shelfCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotNull @Min(1) @Max(1000) Integer facings,
            @NotNull @Min(1) @Max(1000000) Integer capacityEach,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record CapabilityRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank String capability,
            @NotNull Boolean enabled,
            @Min(1) @Max(100000) Integer dailyOrderLimit,
            LocalTime cutoffLocal) {
    }

    public record PickupConfigRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String stagingAreaCode,
            @NotNull @Min(1) @Max(336) Integer holdHours,
            @NotBlank String verificationMethod,
            @NotNull @Min(0) @Max(500) Integer curbsideSpaces) {
    }

    public record ServiceRegionRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String storeCode,
            @NotBlank @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String countryCode,
            @NotBlank @Pattern(regexp = POSTAL_PREFIX, message = POSTAL_PREFIX_MESSAGE) String postalPrefix,
            @NotBlank String serviceType,
            @NotNull @Min(1) @Max(99) Integer priority) {
    }
}
