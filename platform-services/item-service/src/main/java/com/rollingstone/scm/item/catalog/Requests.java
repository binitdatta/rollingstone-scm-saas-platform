package com.rollingstone.scm.item.catalog;

import java.math.BigDecimal;
import java.time.LocalDate;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request bodies for create (POST) and update (PUT) of each item data type. The same record serves both: on update
 * {@code code} may be omitted (it can never change). Records of this service are referenced by their CODE
 * ({@code productCode}); codes owned by other services are checked there: units of measure, countries and document
 * types with reference-data-service, facilities and legal entities with enterprise-service.
 */
public final class Requests {

    /** Upper-case letters and digits, then also '.', '_' or '-'; at most 64 characters. */
    public static final String CODE = "^[A-Z0-9][A-Z0-9._-]{0,63}$";
    static final String CODE_MESSAGE = "must be upper-case letters, digits, '.', '_' or '-' (at most 64)";
    static final String COUNTRY = "^[A-Z]{2}$";
    static final String COUNTRY_MESSAGE = "must be an ISO 3166 alpha-2 code such as US";

    private Requests() {
    }

    /** Fields every coded type has. */
    public interface Coded {
        String code();

        String name();

        String description();
    }

    /** Brands: code, name and description only. */
    public record SimpleRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description) implements Coded {
    }

    public record MerchandiseCategoryRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String parentCode) implements Coded {
    }

    public record ProductRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String categoryCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String brandCode,
            @NotBlank @Size(max = 64) String productType) implements Coded {
    }

    public record HandlingProfileRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            Boolean fragile,
            Boolean stackable,
            @Min(1) @Max(99) Integer maxStackCount,
            Boolean requiresOrientation) implements Coded {
    }

    public record TemperatureProfileRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotNull @DecimalMin("-80") @DecimalMax("60") @Digits(integer = 4, fraction = 2) BigDecimal minimumC,
            @NotNull @DecimalMin("-80") @DecimalMax("60") @Digits(integer = 4, fraction = 2) BigDecimal maximumC) implements Coded {
    }

    public record HazmatProfileRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @Pattern(regexp = "^[0-9]{4}$", message = "must be the 4 digits of the UN number, e.g. 1263") String unNumber,
            @NotBlank @Size(max = 16) String hazardClass,
            @Pattern(regexp = "^(I|II|III)$", message = "must be I, II or III") String packingGroup,
            @Size(max = 500) String safetyDocumentRef) implements Coded {
    }

    public record ItemRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String productCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String baseUomCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String handlingProfileCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String temperatureProfileCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String hazmatProfileCode,
            Boolean lotControlled,
            Boolean serialControlled,
            Boolean catchWeight,
            @Min(1) @Max(36500) Integer shelfLifeDays,
            @Min(0) @Max(36500) Integer minRemainingDays,
            @Pattern(regexp = "^(FIFO|FEFO|LIFO)$", message = "must be FIFO, FEFO or LIFO") String rotationMethod) implements Coded {
    }

    public record AssortmentRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Size(max = 64) String channel) implements Coded {
    }

    // ------------------------------------------------------------------ details of an item (addressed by id)

    public record ItemVariantAttributeRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String attributeCode,
            @NotBlank @Size(max = 255) String attributeValue) {
    }

    public record ItemPackagingRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String packageCode,
            @NotBlank @Pattern(regexp = "^(EACH|INNER|CASE|PALLET|OTHER)$", message = "must be EACH, INNER, CASE, PALLET or OTHER") String packageLevel,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal baseQuantity,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 11, fraction = 3) BigDecimal lengthMm,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 11, fraction = 3) BigDecimal widthMm,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 11, fraction = 3) BigDecimal heightMm,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 13, fraction = 3) BigDecimal grossWeightG,
            @DecimalMin(value = "0") @Digits(integer = 13, fraction = 3) BigDecimal netWeightG) {
    }

    public record ItemBarcodeRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String packageCode,
            @NotBlank @Pattern(regexp = "^[\\x21-\\x7E]{1,128}$", message = "must be 1 to 128 printable ASCII characters without spaces") String barcode,
            @NotBlank @Pattern(regexp = "^(GTIN8|GTIN12|GTIN13|GTIN14|CODE128|OTHER)$", message = "must be GTIN8, GTIN12, GTIN13, GTIN14, CODE128 or OTHER") String symbology) {
    }

    public record ItemSubstitutionRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String substituteItemCode,
            @NotNull @Min(1) @Max(99) Integer priority,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal quantityRatio) {
    }

    public record KitComponentRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String kitItemCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String componentItemCode,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal quantity) {
    }

    public record ItemFacilityProfileRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String inventoryOwnerCode,
            @DecimalMin("0") @Digits(integer = 14, fraction = 6) BigDecimal minPickQuantity,
            @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 6) BigDecimal maxPickQuantity,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String preferredPickUomCode,
            @Size(max = 64) String storageClass) {
    }

    public record ItemDocumentRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String documentType,
            @NotBlank @Size(max = 512) @Pattern(regexp = "^[A-Za-z0-9!_.*'()/-]+$", message = "must be an object storage key (letters, digits and !_.*'()/- only)") String objectKey,
            @NotBlank @Pattern(regexp = "^[0-9a-fA-F]{64}$", message = "must be the SHA-256 of the file as 64 hex characters") String sha256,
            LocalDate expiresOn) {
    }

    public record ItemTradeClassificationRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotBlank @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String countryCode,
            @NotBlank @Pattern(regexp = "^[0-9]{6}([0-9]{2}){0,2}$", message = "must be the HS code as 6, 8 or 10 digits without dots") String tariffCode,
            @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String originCountryCode,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }

    public record AssortmentItemRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String assortmentCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotNull LocalDate validFrom,
            LocalDate validTo) {
    }
}
