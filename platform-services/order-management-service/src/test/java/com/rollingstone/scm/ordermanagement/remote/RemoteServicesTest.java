package com.rollingstone.scm.ordermanagement.remote;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RemoteServicesTest {

    @Test
    void theErrorCodeIsReadFromTheWholeProblemBody() {
        String longDetail = "x".repeat(2000);
        String body = "{\"type\":\"about:blank\",\"title\":\"Business rule\",\"status\":422,\"detail\":\"" + longDetail
                + "\",\"errorCode\" : \"INSUFFICIENT_AVAILABLE\"}";
        assertThat(RemoteServices.errorCode(body)).isEqualTo("INSUFFICIENT_AVAILABLE");
        assertThat(RemoteServices.errorCode("<html>Bad gateway</html>")).isNull();
        assertThat(RemoteServices.errorCode(null)).isNull();
    }
}
