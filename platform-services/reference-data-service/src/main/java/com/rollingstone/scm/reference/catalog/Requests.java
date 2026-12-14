package com.rollingstone.scm.reference.catalog;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.rollingstone.scm.reference.model.Incoterm;

/**
 * Request bodies for create (POST) and update (PUT) of each reference type. The same record serves both: on update
 * {@code code} may be omitted (it can never change) and references to other records are given by their CODE.
 */
public final class Requests {

    /** Upper-case letters and digits, then also '.', '_' or '-'; at most 64 characters. */
    public static final String CODE = "^[A-Z0-9][A-Z0-9._-]{0,63}$";
    static final String CODE_MESSAGE = "must be upper-case letters, digits, '.', '_' or '-' (at most 64)";

    private Requests() {
    }

    /** Fields every coded type has. */
    public interface Coded {
        String code();

        String name();

        String description();
    }

    public record CountryRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = "^[A-Z]{2}$", message = "must be two upper-case letters (ISO 3166-1 alpha-2)") String iso2,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "must be three upper-case letters (ISO 3166-1 alpha-3)") String iso3)
            implements Coded {
    }

    public record SubdivisionRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String countryCode) implements Coded {
    }

    public record TaxClassificationRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String countryCode) implements Coded {
    }

    public record LanguageRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Size(max = 35) String localeTag) implements Coded {
    }

    public record CurrencyRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "must be three upper-case letters (ISO 4217)") String isoCode,
            @NotNull @Min(0) @Max(6) Integer minorUnits) implements Coded {
    }

    public record ExchangeRateRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String baseCurrency,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String quoteCurrency,
            @NotBlank @Pattern(regexp = "^[A-Z][A-Z_]{1,31}$", message = "must be upper-case letters or '_', e.g. SPOT, BUDGET") String rateType,
            @NotNull Instant effectiveAt,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 12) BigDecimal rate,
            @NotBlank @Size(max = 100) String source) {
    }

    public record PaymentTermRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotNull @Min(0) @Max(999) Integer netDays,
            @Min(0) @Max(999) Integer discountDays,
            @DecimalMin(value = "0", inclusive = false) @DecimalMax(value = "100", inclusive = false) @Digits(integer = 3, fraction = 4)
            BigDecimal discountPercent) implements Coded {
    }

    public record IncotermRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotNull @Min(1936) @Max(2100) Integer editionYear,
            @NotNull Incoterm.TransportScope transportScope) implements Coded {
    }

    public record UomDimensionRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description) implements Coded {
    }

    public record UnitOfMeasureRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String dimensionCode,
            @NotBlank @Size(max = 24) String symbol,
            @NotNull @Min(0) @Max(9) Integer decimalPlaces) implements Coded {
    }

    public record UomConversionRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String fromUom,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String toUom,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 15, fraction = 9) BigDecimal numerator,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 15, fraction = 9) BigDecimal denominator) {
    }

    public record BusinessCalendarRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Size(max = 64) String timeZone) implements Coded {
    }

    public record ReasonCategoryRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description) implements Coded {
    }

    public record ReasonCodeRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String categoryCode,
            Boolean approvalRequired) implements Coded {
    }

    public record DocumentTypeRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @Min(0) @Max(36500) Integer retentionDays) implements Coded {
    }
}
