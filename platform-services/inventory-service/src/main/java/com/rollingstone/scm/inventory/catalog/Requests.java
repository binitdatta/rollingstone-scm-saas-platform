package com.rollingstone.scm.inventory.catalog;

import java.time.LocalDate;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request bodies of the setup types. Bean validation checks shape (required, length, pattern); the handlers check
 * meaning (references, dates, nesting). Codes of other services travel as codes and are checked with their owner.
 */
public final class Requests {

    /** Upper-case letters and digits, then also '.', '_' or '-'; at most 64 characters. */
    public static final String CODE = "^[A-Z0-9][A-Z0-9._-]{0,63}$";
    public static final String CODE_MESSAGE = "must be upper-case letters, digits, '.', '_' or '-' (at most 64)";
    public static final String COUNTRY = "^[A-Z]{2}$";
    public static final String COUNTRY_MESSAGE = "must be an ISO 3166 alpha-2 code such as US";
    /** Codes printed by others (a lot code, an LPN, a location barcode) may be mixed case but never contain spaces. */
    public static final String EXTERNAL = "^[A-Za-z0-9][A-Za-z0-9._:/#-]{0,63}$";
    public static final String EXTERNAL_MESSAGE = "must be letters, digits, '.', '_', ':', '/', '#' or '-' without spaces (at most 64)";
    /** GS1 SSCC: 18 digits. */
    public static final String SSCC = "^[0-9]{18}$";

    private Requests() {
    }

    /** An owner: its own code here and the enterprise legal entity that legally owns the stock. */
    public record OwnerRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String ownerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String legalEntityCode,
            @NotBlank String ownerStatus) {
    }

    public record StockStatusRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String statusCode,
            @NotBlank @Size(max = 200) String description,
            @NotNull Boolean allocatable,
            @NotNull Boolean sellable) {
    }

    public record LotRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String ownerCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String itemCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lotCode,
            LocalDate manufacturedOn,
            LocalDate expiresOn,
            @Pattern(regexp = COUNTRY, message = COUNTRY_MESSAGE) String originCountry) {
    }

    /** A handling unit: where and whose it is, its licence plate and type; the location changes only by moving it. */
    public record HandlingUnitRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String ownerCode,
            @NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String lpn,
            @NotBlank String huType,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String parentLpn,
            @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String locationCode,
            String huStatus,
            @Pattern(regexp = SSCC, message = "must be the 18 digits of a GS1 SSCC") String sscc) {
    }
}
