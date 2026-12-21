package com.rollingstone.scm.warehouseoutbound.engine;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OutboundIntakeTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String RELEASED = """
            {"orderNumber":"SO-1","fulfillmentNumber":"SO-1-F1","facilityCode":"DC-CHI","ownerCode":"ACME-US","customerCode":"MW-100045",
             "channelCode":"WEB","fulfillmentMethod":"SHIP","serviceLevel":"EXPRESS","commandId":"0b9d3c39-9f8e-4b1f-8c51-0e5a6f2c1d11",
             "promiseAt":"2026-12-24T17:00:00Z",
             "shipTo":{"name":"Midwest Mart","line1":"1 Main St","city":"Chicago","subdivision":"IL","postalCode":"60601","countryCode":"US"},
             "lines":[{"lineNumber":1,"itemCode":"cola-330-can","quantity":2,"uomCode":"CS24","baseQuantity":48,"baseUomCode":"EA",
                       "baseUnitsPerUom":24,"allocationKey":"OM-SO-1-1-a"},
                      {"lineNumber":2,"itemCode":"COLA-330-CAN","quantity":"3","uomCode":"EA","baseQuantity":"3","allocationKey":"OM-SO-1-2-a"}]}""";

    private static JsonNode node(String s) {
        return JSON.readTree(s);
    }

    @Test
    void readsWhatTheWarehouseNeeds() {
        OutboundIntake.Released r = OutboundIntake.parse(node(RELEASED));
        assertThat(r).isNotNull();
        assertThat(r.ownerCode()).isEqualTo("ACME-US");
        assertThat(r.commandId().toString()).isEqualTo("0b9d3c39-9f8e-4b1f-8c51-0e5a6f2c1d11");
        assertThat(r.promiseAt()).isNotNull();
        assertThat(r.shipTo()).containsEntry("city", "Chicago").containsEntry("name", "Midwest Mart");
        assertThat(r.lines()).hasSize(2);
        assertThat(r.lines().get(0).itemCode()).isEqualTo("COLA-330-CAN");
        assertThat(r.lines().get(0).baseQuantity()).isEqualByComparingTo("48");
        assertThat(r.lines().get(0).baseUnitsPerUom()).isEqualByComparingTo("24");
        // no factor sent: derived from base / quantity; no base unit sent: the line's unit
        assertThat(r.lines().get(1).baseUnitsPerUom()).isEqualByComparingTo("1");
        assertThat(r.lines().get(1).baseUom()).isEqualTo("EA");
    }

    @Test
    void anEventWithoutOwnerOrAllocationKeyIsSkipped() {
        assertThat(OutboundIntake.parse(node(RELEASED.replace("\"ownerCode\":\"ACME-US\",", "")))).isNull();
        assertThat(OutboundIntake.parse(node(RELEASED.replace("\"allocationKey\":\"OM-SO-1-2-a\"", "\"allocationKey\":null")))).isNull();
        assertThat(OutboundIntake.parse(node(RELEASED.replace("\"commandId\":\"0b9d3c39-9f8e-4b1f-8c51-0e5a6f2c1d11\"", "\"commandId\":\"nope\"")))).isNull();
        assertThat(OutboundIntake.parse(node("{\"orderNumber\":\"SO-1\"}"))).isNull();
    }

    @Test
    void auditEntityTypesFollowTheAggregateName() {
        assertThat(OutboundJournal.entityType("OutboundOrder")).isEqualTo("OUTBOUND_ORDER");
        assertThat(OutboundJournal.entityType("PickInventoryCommand")).isEqualTo("PICK_INVENTORY_COMMAND");
    }
}
