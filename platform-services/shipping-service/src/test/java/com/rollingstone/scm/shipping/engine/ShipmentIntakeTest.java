package com.rollingstone.scm.shipping.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ShipmentIntakeTest {

    /** The data of an OutboundStaged event as warehouse-outbound-service publishes it (quantities may come as text: "12"). */
    private static final String STAGED = """
            {"outboundId":7,"outboundNumber":"OB-261221-AAAAAA","orderNumber":"SO-261221-BBBBBB","fulfillmentNumber":"FO-261221-CCCCCC",
             "facilityCode":"DC-CHI","ownerCode":"ACME-US","customerCode":"ACME-RETAIL","serviceLevel":"STANDARD","shipBy":"2026-12-24T17:00:00Z",
             "shipTo":{"name":"Acme Store 12","line1":"1 Main St","line2":null,"city":"Chicago","subdivision":"IL","postalCode":"60601","countryCode":"US"},
             "lines":[{"outboundLineId":11,"lineNumber":1,"itemCode":"cola-330-can","pickedQuantity":20,"baseUomCode":"EA"},
                      {"outboundLineId":12,"lineNumber":2,"itemCode":"WATER-1L","pickedQuantity":0,"baseUomCode":"EA"}],
             "containers":[{"containerId":3,"barcode":"tote-0001","lines":[{"outboundLineId":11,"quantity":"12"},{"outboundLineId":11,"quantity":2}]},
                           {"containerId":4,"barcode":"TOTE-0002","lines":[{"outboundLineId":11,"quantity":6}]}]}""";

    private static JsonNode json(String s) {
        return JsonMapper.builder().build().readTree(s);
    }

    @Test
    void aStagedOrderGivesTheShipmentItsPickedLinesTotesAndShipTo() {
        ShipmentIntake.Staged s = ShipmentIntake.parse(json(STAGED));
        assertThat(s).isNotNull();
        assertThat(s.outboundId()).isEqualTo(7);
        assertThat(s.outboundNumber()).isEqualTo("OB-261221-AAAAAA");
        assertThat(s.facilityCode()).isEqualTo("DC-CHI");
        assertThat(s.shipBy()).isEqualTo(Instant.parse("2026-12-24T17:00:00Z"));
        // a line with nothing picked is not shipped; item codes upper-cased
        assertThat(s.lines()).hasSize(1);
        assertThat(s.lines().get(0).itemCode()).isEqualTo("COLA-330-CAN");
        assertThat(s.lines().get(0).quantity()).isEqualByComparingTo("20");
        // one package per tote, barcodes upper-cased, picks of the same line in one tote added up
        assertThat(s.totes()).extracting(ShipmentIntake.ToteIn::barcode).containsExactly("TOTE-0001", "TOTE-0002");
        assertThat(s.totes().get(0).contents().get(11L)).isEqualByComparingTo("14");
        // null address fields are left out
        assertThat(s.shipTo()).containsEntry("name", "Acme Store 12").containsEntry("postalCode", "60601").doesNotContainKey("line2");
    }

    @Test
    void anEventWithoutTotesOrPickedLinesOrIdentityIsIgnored() {
        assertThat(ShipmentIntake.parse(json(STAGED.replace("\"containers\":[", "\"containers\":[],\"x\":[")))).isNull();
        assertThat(ShipmentIntake.parse(json(STAGED.replace("\"pickedQuantity\":20", "\"pickedQuantity\":0")))).isNull();
        assertThat(ShipmentIntake.parse(json(STAGED.replace("\"facilityCode\":\"DC-CHI\",", "")))).isNull();
        assertThat(ShipmentIntake.parse(json("{}"))).isNull();
    }

    @Test
    void noShipToAndABadShipByAreKeptAsNothing() {
        ShipmentIntake.Staged s = ShipmentIntake.parse(json(STAGED
                .replaceAll("\"shipTo\":\\{[^}]*\\},", "")
                .replace("2026-12-24T17:00:00Z", "tomorrow")));
        assertThat(s).isNotNull();
        assertThat(s.shipTo()).isNull();
        assertThat(s.shipBy()).isNull();
    }
}
