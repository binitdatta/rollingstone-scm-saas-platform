package com.rollingstone.scm.platform;

import static com.rollingstone.scm.platform.support.ApiTestSupport.ACME;
import static com.rollingstone.scm.platform.support.ApiTestSupport.acmeAdmin;
import static com.rollingstone.scm.platform.support.ApiTestSupport.platformAdmin;
import static com.rollingstone.scm.platform.support.ApiTestSupport.uniqueCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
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
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.rollingstone.scm.platform.provisioning.ProvisioningWorker;
import com.rollingstone.scm.platform.support.TestInfrastructure;

/**
 * The durable tenant lifecycle end to end: request (202) -> worker -> steps -> tenant status -> outbox events.
 * The worker's schedule is off in tests; each test drives it with {@link ProvisioningWorker#runOnce()}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
class TenantLifecycleIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ProvisioningWorker worker;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void provisioningFailsWithoutSubscriptionThenSucceedsAfterOneIsAdded() throws Exception {
        String tenantId = createTenant("DEDICATED_DATABASE");

        // 1. PROVISION without a subscription: accepted, then fails in VALIDATE_TENANT with a clear reason.
        String job1 = lifecycle(tenantId, "PROVISION").andExpect(status().isAccepted())
                .andExpect(header().string("Location", containsString("/lifecycle-jobs/")))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.steps", hasSize(5)))
                .andReturn().getResponse().getContentAsString();
        assertThat(tenantStatus(tenantId)).isEqualTo("PROVISIONING");
        drainWorker();
        long jobId1 = ((Number) JsonPath.read(job1, "$.jobId")).longValue();
        mvc.perform(get("/api/v1/tenants/{t}/lifecycle-jobs/{j}", tenantId, jobId1).with(platformAdmin()))
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.errorSummary", containsString("no TRIAL or ACTIVE subscription in force")))
                .andExpect(jsonPath("$.steps[0].stepCode").value("VALIDATE_TENANT"))
                .andExpect(jsonPath("$.steps[0].status").value("FAILED"))
                .andExpect(jsonPath("$.steps[1].status").value("PENDING"));
        assertThat(tenantStatus(tenantId)).isEqualTo("FAILED");
        assertThat(eventTypes(tenantId)).contains("TenantLifecycleFailed");

        // 2. Sell a subscription, retry PROVISION: every step succeeds and the tenant is ACTIVE.
        mvc.perform(post("/api/v1/tenants/{t}/subscriptions", tenantId).with(platformAdmin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"planCode":"PROFESSIONAL","status":"ACTIVE","startsAt":"2026-01-01T00:00:00Z",
                                 "endsAt":"2030-01-01T00:00:00Z","externalContractRef":"CRM-IT-1"}"""))
                .andExpect(status().isCreated());
        String job2 = lifecycle(tenantId, "PROVISION").andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        drainWorker();
        mvc.perform(get("/api/v1/tenants/{t}/lifecycle-jobs/{j}", tenantId, ((Number) JsonPath.read(job2, "$.jobId")).longValue())
                        .with(platformAdmin()))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.steps[*].status", org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("SUCCEEDED"))));
        assertThat(tenantStatus(tenantId)).isEqualTo("ACTIVE");

        // Plan modules became entitlements; one placement per module in a dedicated schema; defaults seeded.
        mvc.perform(get("/api/v1/tenants/{t}/entitlements", tenantId).with(platformAdmin()))
                .andExpect(jsonPath("$", hasSize(15)))
                .andExpect(jsonPath("$[0].effective").value(true));
        mvc.perform(get("/api/v1/tenants/{t}/data-placements", tenantId).with(platformAdmin()))
                .andExpect(jsonPath("$", hasSize(15)))
                .andExpect(jsonPath("$[0].credentialSecretRef", containsString("vault://scm/")));
        mvc.perform(get("/api/v1/tenants/{t}/configurations/inventory.rotation-policy", tenantId).with(platformAdmin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.value").value("FIFO"));
        assertThat(eventTypes(tenantId)).contains("TenantCreated", "TenantLifecycleRequested", "TenantActivated",
                "TenantLifecycleCompleted");

        // 3. Suspend -> resume -> decommission.
        lifecycle(tenantId, "SUSPEND").andExpect(status().isAccepted());
        drainWorker();
        assertThat(tenantStatus(tenantId)).isEqualTo("SUSPENDED");
        lifecycle(tenantId, "RESUME").andExpect(status().isAccepted());
        drainWorker();
        assertThat(tenantStatus(tenantId)).isEqualTo("ACTIVE");
        lifecycle(tenantId, "DECOMMISSION").andExpect(status().isAccepted());
        drainWorker();
        assertThat(tenantStatus(tenantId)).isEqualTo("DECOMMISSIONED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_entitlement e JOIN tenant t USING (tenant_id) "
                + "WHERE t.public_id = ? AND e.enabled", Integer.class, tenantId)).isZero();
        assertThat(jdbc.queryForList("SELECT DISTINCT r.status FROM tenant_database_registry r JOIN tenant t USING (tenant_id) "
                + "WHERE t.public_id = ?", String.class, tenantId)).containsExactly("RETIRED");

        // A decommissioned tenant is read-only and has no lifecycle left.
        mvc.perform(get("/api/v1/tenants/{t}", tenantId).with(platformAdmin()))
                .andExpect(jsonPath("$.allowedOperations", hasSize(0)));
        mvc.perform(put("/api/v1/tenants/{t}/feature-flags/x-test", tenantId).with(platformAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("TENANT_DECOMMISSIONED"));
        lifecycle(tenantId, "RESUME").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("OPERATION_NOT_ALLOWED"));
    }

    @Test
    void lifecycleRulesAreEnforcedSynchronously() throws Exception {
        String tenantId = createTenant("SHARED");
        lifecycle(tenantId, "SUSPEND").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("OPERATION_NOT_ALLOWED"));
        lifecycle(tenantId, "PROVISION").andExpect(status().isAccepted());
        lifecycle(tenantId, "DECOMMISSION").andExpect(status().isUnprocessableContent()); // PROVISIONING allows nothing
        drainWorker();                                                                     // fails: no subscription
        assertThat(tenantStatus(tenantId)).isEqualTo("FAILED");

        // FAILED allows DECOMMISSION. While that job is queued, a second command is a 409, not a queued race.
        lifecycle(tenantId, "DECOMMISSION").andExpect(status().isAccepted());
        lifecycle(tenantId, "DECOMMISSION").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("JOB_ALREADY_RUNNING"));
        drainWorker();
        assertThat(tenantStatus(tenantId)).isEqualTo("DECOMMISSIONED");
    }

    @Test
    void lifecycleCommandsAreIdempotentAndAdminOnly() throws Exception {
        String tenantId = createTenant("SHARED");
        String key = UUID.randomUUID().toString();
        String first = mvc.perform(post("/api/v1/tenants/{t}/lifecycle-jobs", tenantId).with(platformAdmin())
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content("{\"operation\":\"PROVISION\"}"))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        mvc.perform(post("/api/v1/tenants/{t}/lifecycle-jobs", tenantId).with(platformAdmin())
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content("{\"operation\":\"PROVISION\"}"))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.jobId").value((Object) JsonPath.read(first, "$.jobId")));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_provisioning_job j JOIN tenant t USING (tenant_id) "
                + "WHERE t.public_id = ?", Integer.class, tenantId)).isEqualTo(1);
        drainWorker();

        mvc.perform(post("/api/v1/tenants/{t}/lifecycle-jobs", ACME).with(acmeAdmin())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"operation\":\"SUSPEND\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void theSeededInitechTenantDemonstratesAFailedProvisioning() throws Exception {
        // Seeded PENDING with no subscription - the Postman collection and UI guide rely on this.
        assertThat(tenantStatus("9a1b2c3d-4e5f-4a6b-8c7d-8e9f0a1b2c3d")).isIn("PENDING", "FAILED");
    }

    // ------------------------------------------------------------------ helpers

    private String createTenant(String isolation) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/tenants").with(platformAdmin()).header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantCode":"%s","tenantName":"Lifecycle Test","isolationMode":"%s",
                                 "defaultLocale":"en-US","defaultCurrency":"USD","timeZone":"UTC"}"""
                                .formatted(uniqueCode("LIFE"), isolation)))
                .andExpect(status().isCreated()).andReturn();
        return JsonPath.read(r.getResponse().getContentAsString(), "$.tenantId");
    }

    private ResultActions lifecycle(String tenantId, String operation) throws Exception {
        return mvc.perform(post("/api/v1/tenants/{t}/lifecycle-jobs", tenantId).with(platformAdmin())
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("{\"operation\":\"" + operation + "\"}"));
    }

    private void drainWorker() {
        int guard = 0;
        while (worker.runOnce()) {
            assertThat(++guard).as("worker should drain the queue").isLessThan(50);
        }
    }

    private String tenantStatus(String tenantId) {
        return jdbc.queryForObject("SELECT status FROM tenant WHERE public_id = ?", String.class, tenantId);
    }

    private List<String> eventTypes(String tenantId) {
        return jdbc.queryForList("SELECT event_type FROM outbox_event WHERE tenant_public_id = ? ORDER BY occurred_at",
                String.class, tenantId);
    }
}
