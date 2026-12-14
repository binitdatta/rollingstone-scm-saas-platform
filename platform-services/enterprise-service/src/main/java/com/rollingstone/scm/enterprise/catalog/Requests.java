package com.rollingstone.scm.enterprise.catalog;

import java.math.BigDecimal;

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

import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.enterprise.model.FacilityAddress;
import com.rollingstone.scm.enterprise.model.FacilityRelationship;

/**
 * Request bodies for create (POST) and update (PUT) of each master data type. The same record serves both: on update
 * {@code code} may be omitted (it can never change). Other records of this service are referenced by their CODE
 * ({@code organizationCode}); codes owned by reference-data-service (currency, country, subdivision) are checked there.
 */
public final class Requests {

    /** Upper-case letters and digits, then also '.', '_' or '-'; at most 64 characters. */
    public static final String CODE = "^[A-Z0-9][A-Z0-9._-]{0,63}$";
    static final String CODE_MESSAGE = "must be upper-case letters, digits, '.', '_' or '-' (at most 64)";
    static final String COUNTRY = "^[A-Z]{2}$";
    static final String CURRENCY = "^[A-Z]{3}$";
    /** 24-hour clock, HH:mm. */
    static final String TIME = "^([01][0-9]|2[0-3]):[0-5][0-9]$";

    private Requests() {
    }

    /** Fields every coded type has. */
    public interface Coded {
        String code();

        String name();

        String description();
    }

    public record EnterpriseRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @Size(max = 100) String registrationNumber,
            @NotBlank @Pattern(regexp = CURRENCY, message = "must be an ISO 4217 code such as USD") String baseCurrency) implements Coded {
    }

    public record LegalEntityRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String enterpriseCode,
            @NotBlank @Size(max = 255) String registeredName,
            @NotBlank @Pattern(regexp = COUNTRY, message = "must be an ISO 3166 alpha-2 code such as US") String countryCode,
            @Size(max = 255) String taxIdentifierRef,
            @Size(max = 100) String registrationNumber) implements Coded {
    }

    /** Organization types, facility types and capabilities: code, name and description only. */
    public record SimpleRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description) implements Coded {
    }

    public record OrganizationRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String enterpriseCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String legalEntityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String organizationTypeCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String parentCode) implements Coded {
    }

    public record BusinessUnitRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String organizationCode) implements Coded {
    }

    public record CostCenterRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String businessUnitCode,
            @Size(max = 100) String externalFinanceCode) implements Coded {
    }

    public record GeographicRegionRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String parentCode,
            @Pattern(regexp = COUNTRY, message = "must be an ISO 3166 alpha-2 code such as US") String countryCode) implements Coded {
    }

    public record FacilityRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String organizationCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityTypeCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String regionCode,
            @NotBlank @Size(max = 64) String timeZone,
            @DecimalMin("-90") @DecimalMax("90") @Digits(integer = 3, fraction = 6) BigDecimal latitude,
            @DecimalMin("-180") @DecimalMax("180") @Digits(integer = 3, fraction = 6) BigDecimal longitude) implements Coded {
    }

    public record FacilityAddressRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotNull FacilityAddress.Type addressType,
            @NotBlank @Size(max = 255) String line1,
            @Size(max = 255) String line2,
            @NotBlank @Size(max = 100) String city,
            @Pattern(regexp = "^[A-Z]{2}-[A-Z0-9]{1,3}$", message = "must be an ISO 3166-2 code such as US-IL") String subdivision,
            @Size(max = 32) String postalCode,
            @NotBlank @Pattern(regexp = COUNTRY, message = "must be an ISO 3166 alpha-2 code such as US") String countryCode) {
    }

    public record FacilityContactRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String contactRole,
            @NotBlank @Size(max = 200) String displayName,
            @Email @Size(max = 254) String email,
            @Pattern(regexp = "^\\+?[0-9 ()./-]{5,40}$", message = "must be a phone number, e.g. +1 312 555 0100") String phone) {
    }

    public record FacilityOperatingHoursRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotNull @Min(1) @Max(7) Integer weekday,
            @NotBlank @Pattern(regexp = TIME, message = "must be HH:mm (24-hour)") String opensAt,
            @NotBlank @Pattern(regexp = TIME, message = "must be HH:mm (24-hour)") String closesAt,
            Boolean nextDay) {
    }

    public record FacilityCapabilityRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String capabilityCode,
            Boolean enabled,
            JsonNode configuration) {
    }

    public record FacilityRelationshipRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String sourceFacilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String targetFacilityCode,
            @NotNull FacilityRelationship.Type relationshipType) {
    }

    public record DistributionNetworkRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String enterpriseCode) implements Coded {
    }

    public record NetworkFacilityRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String networkCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String networkRole) {
    }

    public record OrganizationFacilityRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String organizationCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String responsibility) {
    }
}
