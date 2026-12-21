package com.rollingstone.scm.warehouseoutbound.catalog;

import jakarta.validation.constraints.NotBlank;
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
    /** References printed by other systems (a customer's PO number, a web order id) may be mixed case, no spaces. */
    public static final String EXTERNAL = "^[A-Za-z0-9][A-Za-z0-9._:/#-]{0,63}$";
    public static final String EXTERNAL_MESSAGE = "must be letters, digits, '.', '_', ':', '/', '#' or '-' without spaces (at most 64)";

    private Requests() {
    }

    /** A pick strategy: method, container type, and optionally the facility it is for and its staging location. */
    public record PickStrategyRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String method,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String containerType,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String stagingLocation) {
    }
}
