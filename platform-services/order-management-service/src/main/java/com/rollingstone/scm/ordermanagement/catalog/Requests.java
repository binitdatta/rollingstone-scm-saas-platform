package com.rollingstone.scm.ordermanagement.catalog;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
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
    /** References printed by other systems (a customer's PO number, a web order id) may be mixed case, no spaces. */
    public static final String EXTERNAL = "^[A-Za-z0-9][A-Za-z0-9._:/#-]{0,63}$";
    public static final String EXTERNAL_MESSAGE = "must be letters, digits, '.', '_', ':', '/', '#' or '-' without spaces (at most 64)";

    private Requests() {
    }

    /** A return policy: how long, up to which value without asking, what it costs. No channel = all without their own. */
    public record ReturnPolicyRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String channelCode,
            @NotNull @Min(1) @Max(3650) Integer returnDays,
            @NotNull @DecimalMin("0") @Digits(integer = 14, fraction = 6)
            BigDecimal autoApproveLimit,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "must be an ISO 4217 code such as USD") String limitCurrency,
            @NotNull @DecimalMin("0") @DecimalMax("100")
            @Digits(integer = 3, fraction = 2) BigDecimal restockingFeePct) {
    }

    /** A sales channel: its kind and, optionally, the facility its orders ship from when none is given. */
    public record SalesChannelRequest(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String code,
            @NotBlank @Size(max = 200) String name,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String channelType,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String defaultFacilityCode) {
    }
}
