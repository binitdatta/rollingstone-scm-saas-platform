package com.rollingstone.scm.warehouseoutbound.remote;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class RemoteServicesTest {

    @Test
    void theErrorCodeIsReadFromTheWholeProblemBody() {
        String longDetail = "x".repeat(2000);
        String body = "{\"type\":\"about:blank\",\"title\":\"Business rule\",\"status\":422,\"detail\":\"" + longDetail
                + "\",\"errorCode\" : \"NOTHING_RESERVED\"}";
        assertThat(RemoteServices.errorCode(body)).isEqualTo("NOTHING_RESERVED");
        assertThat(RemoteServices.errorCode("<html>Bad gateway</html>")).isNull();
        assertThat(RemoteServices.errorCode(null)).isNull();
    }

    @Test
    void anAllocationKeepsOnlyBalancesWithSomethingOpen() {
        String json = """
                {"allocationKey":"OM-SO-1-1-a","id":41,"status":"PARTIALLY_ISSUED","facilityCode":"DC-CHI","ownerCode":"ACME-US","itemCode":"COLA-330-CAN",
                 "requested":48,"reserved":"48.000000","short":0,"issued":"20.000000","released":"0","open":"28",
                 "lines":[{"balance":{"id":7,"locationCode":"WH-CHI-PICK-A-A01-01-A","lotCode":"L1","lpn":"LPN-1"},"reserved":20,"issued":20,"released":0,"open":0},
                          {"balance":{"id":8,"locationCode":"WH-CHI-PICK-A-A01-02-A","lotCode":null,"lpn":null},"reserved":28,"issued":0,"released":0,"open":"28.000000"}]}""";
        RemoteServices.AllocationInfo a = RemoteServices.allocationInfo(JsonMapper.builder().build().readTree(json));
        assertThat(a.id()).isEqualTo(41);
        assertThat(a.issued()).isEqualByComparingTo("20");
        assertThat(a.balances()).hasSize(1);
        assertThat(a.balances().get(0).balanceId()).isEqualTo(8);
        assertThat(a.balances().get(0).locationCode()).isEqualTo("WH-CHI-PICK-A-A01-02-A");
        assertThat(a.balances().get(0).lotCode()).isNull();
        assertThat(a.balances().get(0).open()).isEqualByComparingTo("28");
    }
}
