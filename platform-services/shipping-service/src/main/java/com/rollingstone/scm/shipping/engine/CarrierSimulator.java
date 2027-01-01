package com.rollingstone.scm.shipping.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.shipping.remote.RemoteServices.CarrierInfo;
import com.rollingstone.scm.shipping.remote.RemoteServices.ServiceInfo;

/**
 * Stands in for the carriers' booking and label APIs until carrier integrations exist. It answers the way a parcel
 * carrier does, from the carrier master data (carrier-master-service): it books when the carrier and the service are
 * ACTIVE, the service is a PARCEL service and every package is within the service's weight limit; otherwise it refuses
 * with a reason, as a carrier's API would. Tracking numbers and label texts are made up here and say so.
 *
 * <p>Pure logic, no state: what to write is decided by ShippingService.</p>
 */
@Component
public class CarrierSimulator {

    /** 1 lb = 0.45359237 kg (exactly, by definition). */
    static final BigDecimal KG_PER_LB = new BigDecimal("0.45359237");

    /** What a package is for the carrier: its code (tote barcode) and weight. */
    public record Parcel(String packageCode, BigDecimal weight, String weightUom) {

        BigDecimal kilograms() {
            return toKg(weight, weightUom);
        }
    }

    /** The carrier's answer: booked, or refused with a reason code and a sentence. */
    public record Decision(boolean booked, String reasonCode, String detail) {

        static Decision ok() {
            return new Decision(true, null, null);
        }

        static Decision refused(String reason, String detail) {
            return new Decision(false, reason, detail);
        }
    }

    /**
     * Why this carrier service cannot carry parcels at all (null = it can): the same rules when a carrier is chosen and
     * when it is booked (master data may have changed in between).
     */
    public static Decision serviceProblem(CarrierInfo carrier, String carrierCode, String serviceCode) {
        if (carrier == null) {
            return Decision.refused("UNKNOWN_CARRIER", "There is no carrier " + carrierCode + " in the carrier master data");
        }
        if (!carrier.active()) {
            return Decision.refused("CARRIER_NOT_ACTIVE", "Carrier " + carrierCode + " is " + carrier.status() + " in the carrier master data");
        }
        ServiceInfo s = carrier.services().get(serviceCode);
        if (s == null) {
            return Decision.refused("SERVICE_NOT_OFFERED", "Carrier " + carrierCode + " offers no service " + serviceCode
                    + (carrier.services().isEmpty() ? "" : " (it offers " + String.join(", ", carrier.services().keySet()) + ")"));
        }
        if (!s.active()) {
            return Decision.refused("SERVICE_NOT_ACTIVE", carrierCode + "/" + serviceCode + " is " + s.status() + " in the carrier master data");
        }
        if (!"PARCEL".equals(s.mode())) {
            return Decision.refused("MODE_NOT_PARCEL", carrierCode + "/" + serviceCode + " is a " + s.mode()
                    + " service; shipping books parcel services only (truck loads come later)");
        }
        return null;
    }

    /** The carrier's answer to a booking of these parcels on this service. */
    public Decision book(CarrierInfo carrier, String carrierCode, String serviceCode, List<Parcel> parcels) {
        Decision problem = serviceProblem(carrier, carrierCode, serviceCode);
        if (problem != null) {
            return problem;
        }
        BigDecimal max = carrier.services().get(serviceCode).maxWeightKg();
        if (max != null) {
            for (Parcel p : parcels) {
                BigDecimal kg = p.kilograms();
                if (kg.compareTo(max) > 0) {
                    return Decision.refused("OVER_WEIGHT_LIMIT", "Package " + p.packageCode() + " weighs " + kg.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
                            + " kg; " + carrierCode + "/" + serviceCode + " takes at most " + max.stripTrailingZeros().toPlainString() + " kg a package");
                }
            }
        }
        return Decision.ok();
    }

    /**
     * A tracking number the simulated carrier gives a package: carrier code, the package id (9 digits), the label
     * version and a check digit (Luhn, like most carriers). Unique: package ids are unique in the database.
     */
    public static String trackingNumber(String carrierCode, long packageId, int labelVersion) {
        String digits = String.format(Locale.ROOT, "%09d%d", packageId, labelVersion % 10);
        return carrierCode + digits + luhn(digits);
    }

    static int luhn(String digits) {
        int sum = 0;
        boolean twice = true;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (twice) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            twice = !twice;
        }
        return (10 - sum % 10) % 10;
    }

    /** The label text: what a thermal printer would print, marked as made by the simulator. At most 2000 characters. */
    public static String labelText(String carrierCode, String serviceCode, String trackingNumber, String shipmentNumber, String packageCode,
                                   int packageNo, int packages, BigDecimal weight, String weightUom, String facilityCode, Map<String, String> shipTo) {
        StringBuilder b = new StringBuilder();
        b.append(carrierCode).append(' ').append(serviceCode).append('\n');
        b.append("TRACKING ").append(trackingNumber).append('\n');
        b.append("SHIP TO\n");
        if (shipTo != null) {
            for (String f : List.of("name", "line1", "line2")) {
                if (shipTo.get(f) != null) {
                    b.append("  ").append(shipTo.get(f)).append('\n');
                }
            }
            b.append("  ").append(join(shipTo.get("city"), shipTo.get("subdivision"), shipTo.get("postalCode"))).append('\n');
            if (shipTo.get("countryCode") != null) {
                b.append("  ").append(shipTo.get("countryCode")).append('\n');
            }
        }
        b.append("FROM ").append(facilityCode).append('\n');
        b.append("SHIPMENT ").append(shipmentNumber).append("  PACKAGE ").append(packageNo).append(" OF ").append(packages)
                .append(" (").append(packageCode).append(")\n");
        b.append("WEIGHT ").append(weight.stripTrailingZeros().toPlainString()).append(' ').append(weightUom).append('\n');
        b.append("STAND-IN LABEL - CARRIER SIMULATOR - NOT FOR CARRIER USE");
        String s = b.toString();
        return s.length() > 2000 ? s.substring(0, 2000) : s;
    }

    public static BigDecimal toKg(BigDecimal weight, String uom) {
        return "LB".equals(uom) ? weight.multiply(KG_PER_LB) : weight;
    }

    private static String join(String... parts) {
        StringBuilder b = new StringBuilder();
        for (String p : parts) {
            if (p != null && !p.isBlank()) {
                if (!b.isEmpty()) {
                    b.append(' ');
                }
                b.append(p);
            }
        }
        return b.toString();
    }
}
