package com.rollingstone.scm.platform;

import static com.rollingstone.scm.platform.support.ApiTestSupport.ACME;
import static com.rollingstone.scm.platform.support.ApiTestSupport.ACME_GROUP_ORG;
import static com.rollingstone.scm.platform.support.ApiTestSupport.ACME_US_ORG;
import static com.rollingstone.scm.platform.support.ApiTestSupport.GLOBEX;
import static com.rollingstone.scm.platform.support.ApiTestSupport.acmeAdmin;
import static com.rollingstone.scm.platform.support.ApiTestSupport.acmeViewer;
import static com.rollingstone.scm.platform.support.ApiTestSupport.globexAdmin;
import static com.rollingstone.scm.platform.support.ApiTestSupport.platformAdmin;
import static com.rollingstone.scm.platform.support.ApiTestSupport.platformSupport;
import static com.rollingstone.scm.platform.support.ApiTestSupport.uniqueCode;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.rollingstone.scm.platform.support.TestInfrastructure;

/** Organizations, settings, subscriptions, identity, catalog, placement and outbox APIs. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
class TenantDataApiIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    // ------------------------------------------------------------------ organizations

    @Test
    void tenantAdminsManageTheirOwnHierarchyWithRulesEnforced() throws Exception {
        String code = uniqueCode("ACME-MX");
        String created = mvc.perform(post("/api/v1/tenants/{t}/organizations", ACME).with(acmeAdmin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationCode":"%s","organizationName":"ACME Mexico S.A. de C.V.",
                                 "organizationType":"LEGAL_ENTITY","parentOrganizationId":"%s","countryCode":"MX"}"""
                                .formatted(code, ACME_GROUP_ORG)))
                .andExpect(status().isCreated())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.parentOrganizationId").value(ACME_GROUP_ORG))
                .andReturn().getResponse().getContentAsString();
        String mexico = JsonPath.read(created, "$.organizationId");

        // An ENTERPRISE is always a root.
        mvc.perform(post("/api/v1/tenants/{t}/organizations", ACME).with(acmeAdmin()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationCode":"%s","organizationName":"Nested","organizationType":"ENTERPRISE",
                                 "parentOrganizationId":"%s"}""".formatted(uniqueCode("BAD"), ACME_GROUP_ORG)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("ENTERPRISE_MUST_BE_ROOT"));

        // Cycle: put ACME-US under its own descendant ACME-MX? (MX is a sibling, so first put MX under US, then US under MX.)
        mvc.perform(put("/api/v1/tenants/{t}/organizations/{o}", ACME, mexico).with(acmeAdmin()).header("If-Match", "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName":"ACME Mexico S.A. de C.V.","organizationType":"LEGAL_ENTITY",
                                 "status":"ACTIVE","parentOrganizationId":"%s","countryCode":"MX"}""".formatted(ACME_US_ORG)))
                .andExpect(status().isOk()).andExpect(header().string("ETag", "\"1\""));
        String usEtag = mvc.perform(get("/api/v1/tenants/{t}/organizations/{o}", ACME, ACME_US_ORG).with(acmeAdmin()))
                .andReturn().getResponse().getHeader("ETag");
        mvc.perform(put("/api/v1/tenants/{t}/organizations/{o}", ACME, ACME_US_ORG).with(acmeAdmin()).header("If-Match", usEtag)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName":"ACME Retail USA, Inc.","organizationType":"LEGAL_ENTITY",
                                 "status":"ACTIVE","parentOrganizationId":"%s","countryCode":"US"}""".formatted(mexico)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("ORGANIZATION_CYCLE"));

        // Self-parent: the rule the original CHECK constraint tried (and failed on MySQL 8) to express.
        mvc.perform(put("/api/v1/tenants/{t}/organizations/{o}", ACME, mexico).with(acmeAdmin()).header("If-Match", "\"1\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName":"ACME Mexico","organizationType":"LEGAL_ENTITY",
                                 "status":"ACTIVE","parentOrganizationId":"%s","countryCode":"MX"}""".formatted(mexico)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("ORGANIZATION_CYCLE"));

        // An organization with active business units cannot be deactivated.
        mvc.perform(post("/api/v1/tenants/{t}/organizations/{o}/business-units", ACME, mexico).with(acmeAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"unitCode\":\"MX-RETAIL\",\"unitName\":\"Retail Mexico\"}"))
                .andExpect(status().isCreated());
        mvc.perform(put("/api/v1/tenants/{t}/organizations/{o}", ACME, mexico).with(acmeAdmin()).header("If-Match", "\"1\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"organizationName":"ACME Mexico","organizationType":"LEGAL_ENTITY",
                                 "status":"INACTIVE","parentOrganizationId":"%s","countryCode":"MX"}""".formatted(ACME_US_ORG)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("ORGANIZATION_HAS_ACTIVE_CHILDREN"));
    }

    @Test
    void viewersReadButCannotWriteAndNobodyCrossesTenants() throws Exception {
        mvc.perform(get("/api/v1/tenants/{t}/organizations", ACME).with(acmeViewer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(4))));
        mvc.perform(post("/api/v1/tenants/{t}/organizations", ACME).with(acmeViewer()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"organizationCode\":\"X1\",\"organizationName\":\"X\",\"organizationType\":\"ENTERPRISE\"}"))
                .andExpect(status().isForbidden());
        // Globex admin aiming at an ACME organization through the Globex tenant: not found.
        mvc.perform(get("/api/v1/tenants/{t}/organizations/{o}", GLOBEX, ACME_US_ORG).with(globexAdmin()))
                .andExpect(status().isNotFound());
        // Platform support reads everything but changes nothing.
        mvc.perform(get("/api/v1/tenants/{t}/organizations", GLOBEX).with(platformSupport())).andExpect(status().isOk());
        mvc.perform(post("/api/v1/tenants/{t}/organizations", GLOBEX).with(platformSupport()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"organizationCode\":\"X2\",\"organizationName\":\"X\",\"organizationType\":\"ENTERPRISE\"}"))
                .andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ settings

    @Test
    void configurationAndFlagsAreVersionedUpserts() throws Exception {
        String key = "picking.max-lines-" + System.nanoTime() % 100000;
        mvc.perform(put("/api/v1/tenants/{t}/configurations/{k}", ACME, key).with(acmeAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"value\":{\"perTote\":40},\"description\":\"Tote capacity\"}"))
                .andExpect(status().isCreated()).andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.value.perTote").value(40));
        mvc.perform(put("/api/v1/tenants/{t}/configurations/{k}", ACME, key).with(acmeAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"value\":{\"perTote\":45}}"))
                .andExpect(status().isPreconditionRequired());
        mvc.perform(put("/api/v1/tenants/{t}/configurations/{k}", ACME, key).with(acmeAdmin()).header("If-Match", "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"value\":{\"perTote\":45}}"))
                .andExpect(status().isOk()).andExpect(header().string("ETag", "\"1\""));
        mvc.perform(put("/api/v1/tenants/{t}/configurations/{k}", ACME, "Bad Key!").with(acmeAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"value\":1}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_CONFIGURATION_KEY"));
        mvc.perform(get("/api/v1/tenants/{t}/feature-flags", ACME).with(acmeViewer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].featureCode", hasItem("wms.wave-planning-v2")));
    }

    // ------------------------------------------------------------------ subscriptions & entitlements

    @Test
    void commercialDataIsReadableByTheTenantButOnlyChangedByThePlatform() throws Exception {
        mvc.perform(get("/api/v1/tenants/{t}/subscriptions", ACME).with(acmeViewer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].planCode").value("ENTERPRISE"))
                .andExpect(jsonPath("$[0].inForce").value(true));
        mvc.perform(post("/api/v1/tenants/{t}/subscriptions", ACME).with(acmeAdmin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planCode\":\"ENTERPRISE\",\"status\":\"ACTIVE\",\"startsAt\":\"2027-01-01T00:00:00Z\"}"))
                .andExpect(status().isForbidden());
        // Overlaps the open-ended ACME subscription.
        mvc.perform(post("/api/v1/tenants/{t}/subscriptions", ACME).with(platformAdmin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planCode\":\"ENTERPRISE\",\"status\":\"ACTIVE\",\"startsAt\":\"2027-01-01T00:00:00Z\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("SUBSCRIPTION_OVERLAP"));
        mvc.perform(post("/api/v1/tenants/{t}/subscriptions", ACME).with(platformAdmin()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planCode\":\"ENTERPRISE\",\"status\":\"CANCELLED\",\"startsAt\":\"2027-01-01T00:00:00Z\","
                                + "\"endsAt\":\"2026-01-01T00:00:00Z\"}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errorCode").value("INVALID_PERIOD"));
        mvc.perform(get("/api/v1/tenants/{t}/entitlements/WMS_INBOUND", GLOBEX).with(globexAdmin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.limits.maxFacilities").value(10));
    }

    // ------------------------------------------------------------------ identity

    @Test
    void principalsMustComeFromATrustedIssuerAndGetOrganizationAccess() throws Exception {
        String subject = "kc-" + System.nanoTime();
        mvc.perform(post("/api/v1/tenants/{t}/principals", ACME).with(acmeAdmin()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"issuerUri":"https://evil.example.com/realms/x","subjectId":"%s","principalType":"USER"}""".formatted(subject)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errorCode").value("ISSUER_NOT_TRUSTED"));
        String principal = mvc.perform(post("/api/v1/tenants/{t}/principals", ACME).with(acmeAdmin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"issuerUri":"http://localhost:8080/realms/rollingstone-scm","subjectId":"%s",
                                 "principalType":"USER","displayName":"Dock Supervisor"}""".formatted(subject)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long principalId = ((Number) JsonPath.read(principal, "$.principalId")).longValue();
        mvc.perform(put("/api/v1/tenants/{t}/principals/{p}/organization-access/{o}", ACME, principalId, ACME_US_ORG)
                        .with(acmeAdmin()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.organizationAccess[0].organizationId").value(ACME_US_ORG))
                .andExpect(jsonPath("$.organizationAccess[0].active").value(true));
        mvc.perform(delete("/api/v1/tenants/{t}/principals/{p}/organization-access/{o}", ACME, principalId, ACME_US_ORG)
                        .with(acmeAdmin()))
                .andExpect(status().isNoContent());
        // Trusting a new issuer is a platform decision.
        mvc.perform(post("/api/v1/tenants/{t}/identity-providers", ACME).with(acmeAdmin()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"issuerUri":"https://login.acme.example/realms/acme","providerType":"OIDC",
                                 "expectedAudience":"scm","tenantClaimName":"tenant_id","enabled":true}"""))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/tenants/{t}/identity-providers", ACME).with(platformAdmin()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"issuerUri":"http://login.acme.example/realms/acme","providerType":"OIDC",
                                 "expectedAudience":"scm","tenantClaimName":"tenant_id","enabled":true}"""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_ISSUER"));
    }

    // ------------------------------------------------------------------ catalog, placement, outbox

    @Test
    void catalogIsPublicToRolesButOwnedByPlatformAdmins() throws Exception {
        mvc.perform(get("/api/v1/plans/PROFESSIONAL").with(acmeViewer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.modules", hasSize(15)));
        mvc.perform(get("/api/v1/modules").with(acmeViewer())).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(greaterThanOrEqualTo(21))));
        mvc.perform(put("/api/v1/plans/ESSENTIALS/modules/ANALYTICS").with(acmeAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"limits\":{\"dashboards\":5}}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/plans/ESSENTIALS/modules/ANALYTICS").with(platformAdmin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"limits\":[1,2]}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_LIMITS"));
    }

    @Test
    void placementAndOutboxAreOperationsDataForPlatformStaffOnly() throws Exception {
        mvc.perform(get("/api/v1/tenants/{t}/data-placements", ACME).with(acmeAdmin())).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/tenants/{t}/data-placements", ACME).with(platformSupport()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].databaseName").exists());
        mvc.perform(put("/api/v1/tenants/{t}/data-placements/WMS_INBOUND", ACME).with(platformAdmin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"databaseHost":"db1","databaseName":"scm_wms_inbound_acme",
                                 "credentialSecretRef":"password=hunter2","status":"ACTIVE"}"""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_SECRET_REF"));

        mvc.perform(get("/api/v1/outbox/stats").with(acmeAdmin())).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/outbox/stats").with(platformSupport()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.byStatus.PENDING").exists());

        // Re-drive: only FAILED events, only platform admins.
        String eventId = "0f0f0f0f-1111-4222-8333-" + String.format("%012d", System.nanoTime() % 1_000_000_000_000L);
        jdbc.update("""
                INSERT INTO outbox_event (event_id, tenant_public_id, aggregate_type, aggregate_id, aggregate_version,
                                          event_type, schema_version, payload, status, attempt_count, next_attempt_at)
                VALUES (?, ?, 'Tenant', ?, 0, 'TenantUpdated', 1, JSON_OBJECT('it', true), 'FAILED', 10, CURRENT_TIMESTAMP(6))""",
                eventId, ACME, ACME);
        mvc.perform(post("/api/v1/outbox/events/{id}/retry", eventId).with(platformSupport())).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/outbox/events/{id}/retry", eventId).with(platformAdmin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.attemptCount").value(0));
        mvc.perform(post("/api/v1/outbox/events/{id}/retry", eventId).with(platformAdmin()))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errorCode").value("EVENT_NOT_FAILED"));
        jdbc.update("DELETE FROM outbox_event WHERE event_id = ?", eventId);
    }
}
