package com.rollingstone.scm.carrier.catalog;

import java.math.BigDecimal;
import java.time.LocalDate;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request bodies, one record per type. Bean validation checks shape (required, length, pattern); the handlers check
 * meaning (references, periods, overlaps). Codes of other services travel as codes and are checked with their owner.
 */
public final class Requests {

    /** Upper-case letters and digits, then also '.', '_' or '-'; at most 64 characters. */
    public static final String CODE = "^[A-Z0-9][A-Z0-9._-]{0,63}$";
    static final String CODE_MESSAGE = "must be upper-case letters, digits, '.', '_' or '-' (at most 64)";
    static final String COUNTRY = "^[A-Z]{2}$";
    static final String COUNTRY_MESSAGE = "must be an ISO 3166 alpha-2 code such as US";
    static final String CURRENCY = "^[A-Z]{3}$";
    static final String CURRENCY_MESSAGE = "must be an ISO 4217 code such as USD";
    /** Numbers others issue (contract, policy, permit numbers) may be mixed case but never contain spaces. */
    public static final String EXTERNAL = "^[A-Za-z0-9][A-Za-z0-9._:/#-]{0,63}$";
    static final String EXTERNAL_MESSAGE = "must be letters, digits, '.', '_', ':', '/', '#' or '-' without spaces (at most 64)";

    /** Standard Carrier Alpha Code: 2 to 4 upper-case letters (NMFTA). */
    static final String SCAC = "^[A-Z]{2,4}$";
    /** The start of a postal code without spaces: 606, 0703, LS, M1. */
    static final String POSTAL_PREFIX = "^[A-Za-z0-9]{1,10}$";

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

    public record EquipmentTypeRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal maxPayloadKg,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal maxCubeM3,
            @NotNull Boolean temperatureControlled) implements Coded {
    }

    public record CarrierRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String legalName,
            @Pattern(regexp = SCAC, message = "must be a SCAC: 2 to 4 upper-case letters") String scac,
            @NotBlank String carrierType,
            @NotBlank @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String registrationCountry) {
    }

    public record CarrierSiteRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String siteCode,
            @NotBlank @Size(max = 200) String name,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String countryCode,
            @Size(max = 64) String postalCode,
            @NotBlank @Size(max = 64) String timeZone) {
    }

    public record CarrierContactRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank String contactRole,
            @NotBlank @Size(max = 200) String contactName,
            @Email @Size(max = 254) String email,
            @Size(max = 64) String phone) {
    }

    public record CarrierEquipmentRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String equipmentTypeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String equipmentCode,
            @NotNull @Min(0) Integer availableCount) {
    }

    public record IntegrationProfileRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank String channel,
            @NotBlank @Size(max = 64) String partnerIdentifier,
            @Size(max = 255) String endpointRef,
            @Size(max = 255) String secretRef) {
    }

    public record CarrierServiceRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String serviceCode,
            @NotBlank @Size(max = 200) String name,
            @NotBlank String mode,
            @NotNull @Min(0) Integer minTransitDays,
            @NotNull @Min(0) Integer maxTransitDays,
            @NotNull Boolean trackingSupported) {
    }

    public record ServiceConstraintRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String serviceCode,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal maxWeightKg,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal maxLengthCm,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal maxGirthCm,
            @NotNull Boolean hazmatAllowed,
            @NotNull Boolean coldChainAllowed) {
    }

    public record TransportZoneRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String countryCode) {
    }

    public record ZoneMemberRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String zoneCode,
            @NotBlank @Pattern(regexp = POSTAL_PREFIX, message = "must be the start of a postal code: 1 to 10 letters or digits, no spaces") String postalPrefix) {
    }

    public record TransportLaneRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String originZoneCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String destinationZoneCode,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal distanceKm) {
    }

    public record CarrierLaneRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String serviceCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String laneCode,
            @NotNull @Min(0) Integer transitDays,
            @NotNull @Min(1) Integer priority,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record CapacityCommitmentRequest(
            @NotNull Long carrierLaneId,
            @NotNull LocalDate capacityDate,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String equipmentTypeCode,
            @NotNull @Min(1) Integer committedLoads,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal committedWeightKg) {
    }

    public record CarrierContractRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String contractNumber,
            @NotBlank @Pattern(regexp = CURRENCY, message = CURRENCY_MESSAGE) String currencyCode,
            @NotNull LocalDate validFrom,
            @NotNull LocalDate validTo,
            @Size(max = 255) String documentRef) {
    }

    public record RateCardRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String contractNumber,
            @NotNull Long carrierLaneId,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String rateCode,
            @NotBlank String rateBasis,
            @NotBlank @Pattern(regexp = CURRENCY, message = CURRENCY_MESSAGE) String currencyCode,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record RateTierRequest(
            @NotNull Long rateCardId,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal lowerBound,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal upperBound,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal unitRate,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal minimumCharge) {
    }

    public record AccessorialRateRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String contractNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String accessorialCode,
            @NotBlank String rateBasis,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal rateValue,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record FuelScheduleRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String contractNumber,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String indexCode,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record FuelTierRequest(
            @NotNull Long scheduleId,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal indexLower,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal indexUpper,
            @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 5, fraction = 4) BigDecimal surchargePercent) {
    }

    public record InsuranceRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String policyNumber,
            @NotBlank String coverageType,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal coverageAmount,
            @NotBlank @Pattern(regexp = CURRENCY, message = CURRENCY_MESSAGE) String currencyCode,
            @NotNull LocalDate validFrom,
            @NotNull LocalDate validTo,
            @NotBlank @Size(max = 255) String documentRef) {
    }

    public record ComplianceDocumentRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank String documentType,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String documentNumber,
            @NotNull LocalDate issuedOn,
            LocalDate expiresOn,
            @NotBlank @Size(max = 255) String objectRef) {
    }
}
