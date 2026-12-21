package com.rollingstone.scm.shipping.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.shipping.engine.CarrierSimulator.Decision;
import com.rollingstone.scm.shipping.engine.CarrierSimulator.Parcel;
import com.rollingstone.scm.shipping.remote.RemoteServices.CarrierInfo;
import com.rollingstone.scm.shipping.remote.RemoteServices.ServiceInfo;

class CarrierSimulatorTest {

    private final CarrierSimulator simulator = new CarrierSimulator();

    private static CarrierInfo sbx() {
        Map<String, ServiceInfo> s = new LinkedHashMap<>();
        s.put("GROUND", new ServiceInfo("GROUND", "Ground", "PARCEL", "ACTIVE", new BigDecimal("68"), true, 1, 5));
        s.put("EXPRESS", new ServiceInfo("EXPRESS", "Express", "PARCEL", "INACTIVE", new BigDecimal("68"), true, 1, 2));
        s.put("LTL-STD", new ServiceInfo("LTL-STD", "LTL", "LTL", "ACTIVE", null, false, 2, 4));
        s.put("NOLIMIT", new ServiceInfo("NOLIMIT", "No limit", "PARCEL", "ACTIVE", null, true, 1, 5));
        return new CarrierInfo("SBX", "ACTIVE", s, true);
    }

    @Test
    void onlyAnActiveParcelServiceOfAnActiveCarrierCanBeUsed() {
        assertThat(CarrierSimulator.serviceProblem(sbx(), "SBX", "GROUND")).isNull();
        assertThat(CarrierSimulator.serviceProblem(null, "ZZZ", "GROUND").reasonCode()).isEqualTo("UNKNOWN_CARRIER");
        assertThat(CarrierSimulator.serviceProblem(new CarrierInfo("LSC", "DRAFT", Map.of(), true), "LSC", "SAME-DAY").reasonCode())
                .isEqualTo("CARRIER_NOT_ACTIVE");
        Decision notOffered = CarrierSimulator.serviceProblem(sbx(), "SBX", "OVERNIGHT");
        assertThat(notOffered.reasonCode()).isEqualTo("SERVICE_NOT_OFFERED");
        assertThat(notOffered.detail()).contains("GROUND", "EXPRESS");
        assertThat(CarrierSimulator.serviceProblem(sbx(), "SBX", "EXPRESS").reasonCode()).isEqualTo("SERVICE_NOT_ACTIVE");
        assertThat(CarrierSimulator.serviceProblem(sbx(), "SBX", "LTL-STD").reasonCode()).isEqualTo("MODE_NOT_PARCEL");
    }

    @Test
    void aPackageOverTheServiceWeightLimitIsRefusedInKilogramsWhateverItWasWeighedIn() {
        assertThat(simulator.book(sbx(), "SBX", "GROUND", List.of(new Parcel("T1", new BigDecimal("12.5"), "KG"))).booked()).isTrue();
        assertThat(simulator.book(sbx(), "SBX", "GROUND", List.of(new Parcel("T1", new BigDecimal("68"), "KG"))).booked()).isTrue();

        Decision kg = simulator.book(sbx(), "SBX", "GROUND",
                List.of(new Parcel("T1", new BigDecimal("10"), "KG"), new Parcel("T2", new BigDecimal("70"), "KG")));
        assertThat(kg.booked()).isFalse();
        assertThat(kg.reasonCode()).isEqualTo("OVER_WEIGHT_LIMIT");
        assertThat(kg.detail()).contains("T2", "70 kg", "68 kg");

        // 150 lb = 68.04 kg: over; 149 lb = 67.59 kg: fine
        Decision lb = simulator.book(sbx(), "SBX", "GROUND", List.of(new Parcel("T1", new BigDecimal("150"), "LB")));
        assertThat(lb.reasonCode()).isEqualTo("OVER_WEIGHT_LIMIT");
        assertThat(lb.detail()).contains("68.04 kg");
        assertThat(simulator.book(sbx(), "SBX", "GROUND", List.of(new Parcel("T1", new BigDecimal("149"), "LB"))).booked()).isTrue();

        assertThat(simulator.book(sbx(), "SBX", "NOLIMIT", List.of(new Parcel("T1", new BigDecimal("900"), "KG"))).booked()).isTrue();
        // the service rules come first
        assertThat(simulator.book(sbx(), "SBX", "LTL-STD", List.of(new Parcel("T1", BigDecimal.ONE, "KG"))).reasonCode()).isEqualTo("MODE_NOT_PARCEL");
    }

    @Test
    void trackingNumbersCarryTheCarrierPackageVersionAndALuhnCheckDigit() {
        String t1 = CarrierSimulator.trackingNumber("SBX", 42, 1);
        String t2 = CarrierSimulator.trackingNumber("SBX", 42, 2);
        assertThat(t1).startsWith("SBX0000000421").hasSize(3 + 9 + 1 + 1);
        assertThat(t2).startsWith("SBX0000000422").isNotEqualTo(t1);
        for (String t : List.of(t1, t2, CarrierSimulator.trackingNumber("SBX", 987654321L, 7))) {
            assertThat(luhnValid(t.substring(3))).as(t).isTrue();
        }
        // the textbook example: 7992739871 has check digit 3
        assertThat(CarrierSimulator.luhn("7992739871")).isEqualTo(3);
    }

    @Test
    void theLabelShowsTrackingShipToAndThatItIsAStandIn() {
        Map<String, String> shipTo = new LinkedHashMap<>();
        shipTo.put("name", "Acme Store 12");
        shipTo.put("line1", "1 Main St");
        shipTo.put("city", "Chicago");
        shipTo.put("subdivision", "IL");
        shipTo.put("postalCode", "60601");
        shipTo.put("countryCode", "US");
        String label = CarrierSimulator.labelText("SBX", "GROUND", "SBX0000000421X", "SH-261221-ABC123", "TOTE-0001", 1, 2,
                new BigDecimal("12.500"), "KG", "DC-CHI", shipTo);
        assertThat(label).contains("SBX GROUND", "TRACKING SBX0000000421X", "Acme Store 12", "Chicago IL 60601", "FROM DC-CHI",
                "PACKAGE 1 OF 2 (TOTE-0001)", "WEIGHT 12.5 KG").endsWith("STAND-IN LABEL - CARRIER SIMULATOR - NOT FOR CARRIER USE");
        assertThat(label.length()).isLessThanOrEqualTo(2000);
    }

    private static boolean luhnValid(String digits) {
        int sum = 0;
        boolean twice = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (twice) {
                d = d * 2 > 9 ? d * 2 - 9 : d * 2;
            }
            sum += d;
            twice = !twice;
        }
        return sum % 10 == 0;
    }
}
