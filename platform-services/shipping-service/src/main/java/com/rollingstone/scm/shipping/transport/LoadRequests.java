package com.rollingstone.scm.shipping.transport;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.rollingstone.scm.shipping.engine.ShippingRequests;

/** Request bodies of the transport commands. Shape is checked here, meaning in {@link LoadService}. Nobody sends a price: it comes from the contract. */
public final class LoadRequests {

    private LoadRequests() {
    }

    /** A new load: weighed shipments of one facility for one delivery area; pallets when a carrier prices by pallet. */
    public record PlanBody(@NotEmpty @Size(max = 200) List<@NotBlank @Size(max = 64) String> shipmentNumbers, @NotNull LocalDate pickupDate,
                           @Min(1) @Max(60) Integer pallets) {
    }

    /** Another pick-up day or number of pallets, while no carrier is asked. */
    public record ReplanBody(@NotNull LocalDate pickupDate, @Min(1) @Max(60) Integer pallets) {
    }

    /** The carrier service the load is offered to; fuelIndex = today's diesel price, for contracts with a fuel surcharge. */
    public record TenderBody(
            @NotBlank @Pattern(regexp = ShippingRequests.CODE, message = ShippingRequests.CODE_MESSAGE) String carrierCode,
            @NotBlank @Pattern(regexp = ShippingRequests.CODE, message = ShippingRequests.CODE_MESSAGE) String serviceCode,
            @DecimalMin("0.01") @DecimalMax("1000") @Digits(integer = 4, fraction = 4) BigDecimal fuelIndex,
            @Min(1) @Max(168) Integer answerWithinHours) {
    }

    /** What the carrier answered: accepted with its own reference (PRO number), or declined with a reason. */
    public record AnswerBody(@NotNull Boolean accepted, @Size(max = 100) String carrierReference, @Size(max = 1000) String reason) {
    }

    public record PackageBody(@NotBlank @Size(max = 100) String packageCode) {
    }

    public record DepartBody(@NotBlank @Size(max = 64) String trailerNumber, @NotBlank @Size(max = 64) String sealNumber) {
    }

    /** PROGRESS, or DELAYED with the new day of delivery. */
    public record TrackingBody(@NotBlank @Pattern(regexp = "^(PROGRESS|DELAYED)$", message = "must be PROGRESS or DELAYED") String eventType,
                               @Size(max = 200) String place, LocalDate expectedDelivery, @Size(max = 1000) String comment) {
    }

    /** What the receiver counted of a shipment: received includes the damaged ones; what is neither received nor refused is missing. */
    public record CountBody(@NotBlank @Size(max = 64) String shipmentNumber, @NotNull @Min(0) @Max(100000) Integer received, @Min(0) @Max(100000) Integer damaged,
                            @Min(0) @Max(100000) Integer refused) {
    }

    public record DeliveryBody(@NotNull LocalDate deliveredOn, @NotBlank @Size(max = 200) String receivedBy, @NotEmpty @Size(max = 200) List<@NotNull @Valid CountBody> shipments,
                               @Size(max = 1000) String comment) {
    }

    public record InvoiceBody(@NotBlank @Size(max = 64) String invoiceNumber, @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
                              @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "must be a currency code like USD") String currencyCode) {
    }
}
