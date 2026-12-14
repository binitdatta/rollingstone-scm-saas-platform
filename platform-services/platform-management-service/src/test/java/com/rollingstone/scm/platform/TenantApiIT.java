package com.rollingstone.scm.platform;

import static com.rollingstone.scm.platform.support.ApiTestSupport.ACME;
import static com.rollingstone.scm.platform.support.ApiTestSupport.GLOBEX;
import static com.rollingstone.scm.platform.support.ApiTestSupport.acmeAdmin;
import static com.rollingstone.scm.platform.support.ApiTestSupport.acmeViewer;
import static com.rollingstone.scm.platform.support.ApiTestSupport.platformAdmin;
import static com.rollingstone.scm.platform.support.ApiTestSupport.platformSupport;
import static com.rollingstone.scm.platform.support.ApiTestSupport.uniqueCode;
import static com.rollingstone.scm.platform.support.ApiTestSupport.unrelatedUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;
import com.rollingstone.scm.platform.support.TestInfrastructure;

/** Tenant registry over HTTP: security, tenant isolation, validation, idempotency, optimistic locking, outbox. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
class TenantApiIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    static String body(String code) {
        return """
                {"tenantCode":"%s","tenantName":"Wayne Logistics","isolationMode":"SHARED",
                 "defaultLocale":"en-US","defaultCurrency":"USD","timeZone":"America/New_York"}""".formatted(code);
    }

    // ------------------------------------------------------------------ authentication & authorization

    @Test
    void anonymousCallsAreRejectedWithProblemJson() throws Exception {
        mvc.perform(get("/api/v1/tenants"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void anAuthenticatedUserWithoutAPlatformRoleIsForbidden() throws Exception {
        mvc.perform(get("/api/v1/tenants").with(unrelatedUser()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }

    @Test
    void platformStaffSeeAllTenantsButTenantUsersOnlyTheirOwn() throws Exception {
        mvc.perform(get("/api/v1/tenants").with(platformSupport()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].tenantId", hasItem(ACME)))
                .andExpect(jsonPath("$.content[*].tenantId", hasItem(GLOBEX)));
        mvc.perform(get("/api/v1/tenants").with(acmeViewer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[*].tenantId", everyItem(is(ACME))));
    }

    @Test
    void anotherTenantIsInvisibleNotForbidden() throws Exception {
        // 404, not 403: a tenant user must not even learn that GLOBEX exists.
        mvc.perform(get("/api/v1/tenants/" + GLOBEX).with(acmeAdmin()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get("/api/v1/tenants/" + GLOBEX + "/organizations").with(acmeAdmin()))
                .andExpect(status().isNotFound());
    }

    @Test
    void onlyPlatformAdminsCreateTenants() throws Exception {
        for (var who : new org.springframework.test.web.servlet.request.RequestPostProcessor[] {acmeAdmin(), platformSupport()}) {
            mvc.perform(post("/api/v1/tenants").with(who).header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON).content(body(uniqueCode("DENIED"))))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void unauthorizedCallersAreRefusedBeforeTheirBodyIsEvenValidated() throws Exception {
        // An empty body would be a 400 for an admin; for a non-admin it must be a 403 - nothing is disclosed.
        mvc.perform(post("/api/v1/tenants").with(platformSupport()).header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/tenants/" + ACME).with(acmeAdmin()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/outbox/stats").with(acmeAdmin())).andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ create: idempotency & validation

    @Test
    void createIsIdempotentPerKey() throws Exception {
        String code = uniqueCode("WAYNE");
        String key = UUID.randomUUID().toString();

        MvcResult first = mvc.perform(post("/api/v1/tenants").with(platformAdmin()).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body(code)))
                .andExpect(status().isCreated())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.allowedOperations", hasItem("PROVISION")))
                .andReturn();
        String tenantId = JsonPath.read(first.getResponse().getContentAsString(), "$.tenantId");
        assertThat(first.getResponse().getHeader("Location")).isEqualTo("/api/v1/tenants/" + tenantId);

        // Network retry with the same key and body: same tenant, nothing created twice.
        mvc.perform(post("/api/v1/tenants").with(platformAdmin()).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body(code)))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.tenantId").value(tenantId));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE tenant_code = ?", Integer.class, code)).isEqualTo(1);

        // Same key, different body: a client bug, refused.
        mvc.perform(post("/api/v1/tenants").with(platformAdmin()).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body(uniqueCode("OTHER"))))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REUSED"));

        // The change was published through the outbox in the same transaction.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = 'TenantCreated'",
                Integer.class, tenantId)).isEqualTo(1);
    }

    @Test
    void createWithoutIdempotencyKeyIsRefused() throws Exception {
        mvc.perform(post("/api/v1/tenants").with(platformAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content(body(uniqueCode("NOKEY"))))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REQUIRED"));
    }

    @Test
    void duplicateTenantCodeIsAConflict() throws Exception {
        mvc.perform(post("/api/v1/tenants").with(platformAdmin()).header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body("ACME")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("TENANT_CODE_EXISTS"));
    }

    @Test
    void invalidRequestsListEveryViolation() throws Exception {
        mvc.perform(post("/api/v1/tenants").with(platformAdmin()).header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantCode":"lower case","tenantName":"","isolationMode":"SHARED",
                                 "defaultLocale":"english","defaultCurrency":"usd","timeZone":"UTC"}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.violations[*].field", hasItem("tenantCode")))
                .andExpect(jsonPath("$.violations[*].field", hasItem("tenantName")))
                .andExpect(jsonPath("$.violations[*].field", hasItem("defaultLocale")))
                .andExpect(jsonPath("$.violations[*].field", hasItem("defaultCurrency")));

        mvc.perform(post("/api/v1/tenants").with(platformAdmin()).header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(uniqueCode("TZ")).replace("America/New_York", "Mars/Olympus")))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("INVALID_TIME_ZONE"));

        mvc.perform(post("/api/v1/tenants").with(platformAdmin()).header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_REQUEST"));
    }

    // ------------------------------------------------------------------ update: optimistic locking

    @Test
    void updateRequiresTheCurrentVersion() throws Exception {
        MvcResult created = mvc.perform(post("/api/v1/tenants").with(platformAdmin())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content(body(uniqueCode("LOCK"))))
                .andExpect(status().isCreated()).andReturn();
        String id = JsonPath.read(created.getResponse().getContentAsString(), "$.tenantId");
        String update = """
                {"tenantName":"Wayne Logistics International","isolationMode":"SHARED","defaultLocale":"en-GB",
                 "defaultCurrency":"GBP","timeZone":"Europe/London"}""";

        mvc.perform(put("/api/v1/tenants/" + id).with(platformAdmin()).contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.errorCode").value("IF_MATCH_REQUIRED"));

        mvc.perform(put("/api/v1/tenants/" + id).with(platformAdmin()).header("If-Match", "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.tenantName").value("Wayne Logistics International"))
                .andExpect(jsonPath("$.updatedBy", not(is((Object) null))));

        // A second client still holding version 0 must not silently overwrite the first client's change.
        mvc.perform(put("/api/v1/tenants/" + id).with(platformAdmin()).header("If-Match", "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.errorCode").value("VERSION_MISMATCH"));
    }

    @Test
    void isolationModeIsFrozenOnceATenantHasData() throws Exception {
        MvcResult acme = mvc.perform(get("/api/v1/tenants/" + ACME).with(platformAdmin())).andExpect(status().isOk()).andReturn();
        String etag = acme.getResponse().getHeader("ETag");
        mvc.perform(put("/api/v1/tenants/" + ACME).with(platformAdmin()).header("If-Match", etag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantName":"ACME Retail","isolationMode":"SHARED","defaultLocale":"en-US",
                                 "defaultCurrency":"USD","timeZone":"America/Chicago"}"""))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("ISOLATION_MODE_LOCKED"));
    }

    @Test
    void correlationIdIsEchoedAndAppearsInErrors() throws Exception {
        mvc.perform(get("/api/v1/tenants/" + UUID.randomUUID()).with(platformAdmin()).header("X-Correlation-Id", "it-corr-12345"))
                .andExpect(status().isNotFound())
                .andExpect(header().string("X-Correlation-Id", "it-corr-12345"))
                .andExpect(jsonPath("$.correlationId").value("it-corr-12345"));
    }

    @Test
    void meExplainsWhatTheCallerMayDo() throws Exception {
        mvc.perform(get("/api/v1/me").with(acmeAdmin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(ACME))
                .andExpect(jsonPath("$.roles", hasItem("TENANT_ADMIN")))
                .andExpect(jsonPath("$.capabilities", hasItem("MANAGE_ORGANIZATIONS")))
                .andExpect(jsonPath("$.capabilities", not(hasItem("MANAGE_TENANTS"))));
    }
}
