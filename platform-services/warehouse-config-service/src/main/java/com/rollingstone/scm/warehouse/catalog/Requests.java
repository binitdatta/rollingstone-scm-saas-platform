package com.rollingstone.scm.warehouse.catalog;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import tools.jackson.databind.JsonNode;

/**
 * Request bodies for create (POST) and update (PUT) of each warehouse configuration type. The same record serves both:
 * on update the fields that identify the record (warehouse, parent, code) must be sent unchanged. Everything inside a
 * warehouse is referenced by the warehouse CODE plus its own code within its parent: a location is
 * {@code warehouseCode + zoneCode + locationCode}. Codes owned by other services are checked there: the facility with
 * enterprise-service, the business calendar with reference-data-service, temperature and handling profiles with
 * item-service.
 */
public final class Requests {

    /** Upper-case letters and digits, then also '.', '_' or '-'; at most 64 characters. */
    public static final String CODE = "^[A-Z0-9][A-Z0-9._-]{0,63}$";
    static final String CODE_MESSAGE = "must be upper-case letters, digits, '.', '_' or '-' (at most 64)";
    /** Location codes are longer: zone, aisle, rack, bay, level and position may all be in them (A1-03-B-02). */
    public static final String LOCATION_CODE = "^[A-Z0-9][A-Z0-9._-]{0,99}$";
    static final String LOCATION_CODE_MESSAGE = "must be upper-case letters, digits, '.', '_' or '-' (at most 100)";
    static final String PART = "^[A-Z0-9]{1,16}$";
    static final String PART_MESSAGE = "must be 1-16 upper-case letters or digits";
    /** What a scanner reads: printable ASCII without spaces. */
    static final String BARCODE = "^[\\x21-\\x7E]{1,128}$";

    private Requests() {
    }

    /** Fields every coded type has. */
    public interface Coded {
        String code();

        String name();

        String description();
    }

    /** Zone types and equipment types: code, name and description only. */
    public record SimpleRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description) implements Coded {
    }

    public record LocationTypeRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            Boolean pickable,
            Boolean reservable,
            Boolean mixedItemAllowed,
            Boolean mixedLotAllowed) implements Coded {
    }

    public record WarehouseRequest(
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Size(max = 1000) String description,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String calendarCode,
            @NotBlank @Size(max = 64) String timeZone) implements Coded {
    }

    public record ZoneRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String zoneTypeCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String temperatureProfileCode) {
    }

    public record AisleRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String zoneCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotNull @Min(0) @Max(100000) Integer traversalOrder) {
    }

    public record RackRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String zoneCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String aisleCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank String rackType) {
    }

    public record LocationRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String zoneCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String aisleCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String rackCode,
            @NotBlank @Pattern(regexp = LOCATION_CODE, message = LOCATION_CODE_MESSAGE) String code,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String locationTypeCode,
            @Pattern(regexp = PART, message = PART_MESSAGE) String bay,
            @Pattern(regexp = PART, message = PART_MESSAGE) String level,
            @Pattern(regexp = PART, message = PART_MESSAGE) String position,
            @Pattern(regexp = BARCODE, message = "must be 1-128 printable characters without spaces") String barcode,
            @Min(0) @Max(9999999) Integer pickSequence,
            String operationalState) {
    }

    public record LocationCapacityRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String zoneCode,
            @NotBlank @Pattern(regexp = LOCATION_CODE, message = LOCATION_CODE_MESSAGE) String locationCode,
            @Digits(integer = 13, fraction = 3) BigDecimal maxWeightKg,
            @Digits(integer = 10, fraction = 6) BigDecimal maxVolumeM3,
            Integer maxPallets,
            @Digits(integer = 11, fraction = 3) BigDecimal lengthMm,
            @Digits(integer = 11, fraction = 3) BigDecimal widthMm,
            @Digits(integer = 11, fraction = 3) BigDecimal heightMm) {
    }

    public record StorageCompatibilityRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String locationTypeCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String handlingClass,
            @NotNull Boolean allowed) {
    }

    public record DockDoorRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank String direction,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String stagingZoneCode,
            @Digits(integer = 5, fraction = 3) BigDecimal maxTrailerLengthM) {
    }

    public record YardPositionRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank String positionType) {
    }

    public record EquipmentRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String equipmentTypeCode,
            @Size(max = 128) String serialNumber,
            @Digits(integer = 11, fraction = 3) BigDecimal maxLoadKg) {
    }

    public record WorkAreaRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @NotBlank String operationType) {
    }

    public record WorkAreaZoneRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String workAreaCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String zoneCode) {
    }

    public record PackingStationRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String workAreaCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank String stationType,
            @Digits(integer = 11, fraction = 3) BigDecimal maxWeightKg) {
    }

    public record PickPathRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank String strategy) {
    }

    public record PickPathStepRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String pickPathCode,
            @NotNull @Min(1) @Max(1000000) Integer sequenceNo,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String zoneCode,
            @NotBlank @Pattern(regexp = LOCATION_CODE, message = LOCATION_CODE_MESSAGE) String locationCode) {
    }

    public record WarehouseStrategyRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank String strategyType,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotNull @Min(1) @Max(999) Integer priority,
            @NotNull JsonNode rules,
            @NotNull Instant effectiveFrom,
            Instant effectiveTo) {
    }

    public record WaveTemplateRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank String fulfillmentType,
            @NotNull @Min(1) @Max(100000) Integer maxOrders,
            @NotNull @Min(1) @Max(1000000) Integer maxOrderLines,
            @NotNull JsonNode selectionRules,
            JsonNode releaseRules) {
    }

    public record LabelTemplateRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String warehouseCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotNull @Min(1) @Max(9999) Integer revision,
            @NotBlank String labelType,
            @NotBlank String templateFormat,
            @NotBlank @Size(max = 512) String templateObjectKey) {
    }

}
