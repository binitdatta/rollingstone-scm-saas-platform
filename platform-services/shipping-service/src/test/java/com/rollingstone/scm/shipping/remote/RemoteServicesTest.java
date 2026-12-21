package com.rollingstone.scm.shipping.remote;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class RemoteServicesTest {

    /** The shape of GET /api/v1/carriers/{code}/profile on carrier-master-service (fields shipping does not read left out). */
    private static final String PROFILE = """
            {"code":"SBX","status":"ACTIVE","qualificationStatus":"QUALIFIED",
             "services":[
               {"carrierCode":"SBX","serviceCode":"EXPRESS","name":"Express","mode":"PARCEL","minTransitDays":1,"maxTransitDays":2,
                "trackingSupported":true,"status":"ACTIVE","limits":{"maxWeightKg":68,"status":"ACTIVE"}},
               {"carrierCode":"SBX","serviceCode":"ground","name":"Ground","mode":"PARCEL","minTransitDays":1,"maxTransitDays":5,
                "trackingSupported":true,"status":"DRAFT","limits":{"maxWeightKg":"30.5","status":"INACTIVE"}},
               {"carrierCode":"SBX","serviceCode":"LTL-STD","name":"LTL","mode":"LTL","minTransitDays":2,"maxTransitDays":4,
                "trackingSupported":false,"status":"ACTIVE"}]}""";

    @Test
    void aCarrierProfileGivesTheServicesWithTheirModeStatusAndWeightLimit() {
        RemoteServices.CarrierInfo c = RemoteServices.carrierInfo(JsonMapper.builder().build().readTree(PROFILE));
        assertThat(c.code()).isEqualTo("SBX");
        assertThat(c.active()).isTrue();
        assertThat(c.known()).isTrue();
        assertThat(c.services()).containsOnlyKeys("EXPRESS", "GROUND", "LTL-STD");

        RemoteServices.ServiceInfo express = c.services().get("EXPRESS");
        assertThat(express.mode()).isEqualTo("PARCEL");
        assertThat(express.active()).isTrue();
        assertThat(express.maxWeightKg()).isEqualByComparingTo("68");
        assertThat(express.trackingSupported()).isTrue();

        // service codes are upper-cased; an INACTIVE limit is no limit; a DRAFT service is not active
        RemoteServices.ServiceInfo ground = c.services().get("GROUND");
        assertThat(ground.active()).isFalse();
        assertThat(ground.maxWeightKg()).isNull();

        // a service without limits has none
        assertThat(c.services().get("LTL-STD").maxWeightKg()).isNull();
    }

    @Test
    void aCarrierThatIsNotActiveIsSaidToBeSo() {
        RemoteServices.CarrierInfo c = RemoteServices.carrierInfo(JsonMapper.builder().build()
                .readTree("{\"code\":\"LSC\",\"status\":\"DRAFT\",\"services\":[]}"));
        assertThat(c.active()).isFalse();
        assertThat(c.services()).isEmpty();
    }
}
