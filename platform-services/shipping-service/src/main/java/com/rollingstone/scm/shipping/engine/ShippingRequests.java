package com.rollingstone.scm.shipping.engine;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request bodies of the shipping commands. The services upper-case codes and drop blanks before these checks (a pack
 * bench terminal sends "sbx" or an empty field), so a controller passes the body on unvalidated. Bean validation checks
 * shape; the services check meaning (status, carrier-master, weights).
 */
public final class ShippingRequests {

    /** A code: upper-case letters, digits, '.', '_' or '-' (carrier SBX, service GROUND). */
    public static final String CODE = "^[A-Z0-9][A-Z0-9._-]{0,63}$";
    public static final String CODE_MESSAGE = "must be upper-case letters, digits, '.', '_' or '-' (at most 64)";

    private ShippingRequests() {
    }

    /** Free text kept with a status change. */
    public record CommentBody(@Size(max = 1000) String comment) {
    }

    /** The parcel carrier service that carries a shipment, as carrier-master-service knows it (SBX / GROUND). */
    public record CarrierBody(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String serviceCode) {
    }

    /** What a package weighs on the pack bench scale: KG or LB. */
    public record WeightBody(
            @NotNull @DecimalMin(value = "0.001") @DecimalMax(value = "1000") @Digits(integer = 14, fraction = 6) BigDecimal weight,
            @NotBlank @Pattern(regexp = "^(KG|LB)$", message = "must be KG or LB") String weightUom) {
    }
}
