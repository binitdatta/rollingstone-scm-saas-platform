package com.rollingstone.scm.platform;

import static com.rollingstone.scm.platform.support.ApiTestSupport.ACME;
import static com.rollingstone.scm.platform.support.ApiTestSupport.GLOBEX;
import static com.rollingstone.scm.platform.support.ApiTestSupport.INITECH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.rollingstone.scm.platform.common.security.Roles;
import com.rollingstone.scm.platform.support.ApiTestSupport;
import com.rollingstone.scm.platform.support.TestInfrastructure;

/** Every page renders for the roles that may see it, hides what they may not, and is protected by CSRF and CSP. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
class UiIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    static RequestPostProcessor user(String username, String tenantId, String... roles) {
        return oidcLogin().idToken(t -> {
            t.subject(UUID.nameUUIDFromBytes(username.getBytes()).toString())
                    .issuer(ApiTestSupport.ISSUER)
                    .claim("preferred_username", username)
                    .claim("name", username)
                    .claim("roles", List.of(roles));
            if (tenantId != null) {
                t.claim("tenant_id", tenantId);
            }
        }).authorities(Roles.toAuthorities(List.of(roles)));
    }

    static RequestPostProcessor admin() {
        return user("platform.admin", null, "platform-admin");
    }

    static RequestPostProcessor support() {
        return user("platform.support", null, "platform-support");
    }

    static RequestPostProcessor acmeViewer() {
        return user("acme.viewer", ACME, "tenant-viewer");
    }

    static RequestPostProcessor globexAdmin() {
        return user("globex.admin", GLOBEX, "tenant-admin");
    }

    @Test
    void landingPageIsPublicAndEverythingElseRedirectsToKeycloak() throws Exception {
        mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Sign in with Keycloak")))
                .andExpect(header().string("Content-Security-Policy", containsString("default-src 'self'")))
                .andExpect(header().string("Content-Security-Policy", not(containsString("unsafe-inline"))))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
        mvc.perform(get("/ui/dashboard"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/oauth2/authorization/keycloak"));
        mvc.perform(get("/css/academy.css")).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/ui/dashboard", "/ui/tenants", "/ui/tenants/new", "/ui/catalog", "/ui/operations/outbox",
            "/ui/operations/outbox?status=FAILED", "/ui/me", "/ui/guide"})
    void platformAdminPagesRender(String path) throws Exception {
        mvc.perform(get(path).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("tc-navbar")))
                .andExpect(content().string(containsString("Sign out")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"overview", "organizations", "subscriptions", "settings", "identity", "placement", "jobs"})
    void everyTenantTabRendersForAdmins(String tab) throws Exception {
        mvc.perform(get("/ui/tenants/{id}", ACME).param("tab", tab).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("ACME Retail")));
    }

    @Test
    void tenantUsersSeeOnlyTheirTenantAndNoAdminControls() throws Exception {
        mvc.perform(get("/ui/tenants").with(acmeViewer()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("ACME Retail")))
                .andExpect(content().string(not(containsString("Globex Distribution"))))
                .andExpect(content().string(not(containsString("Register tenant"))))
                .andExpect(content().string(not(containsString("Operations"))));
        mvc.perform(get("/ui/tenants/{id}", ACME).with(acmeViewer()))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("Edit profile"))))
                .andExpect(content().string(not(containsString("Data placement"))));
        // Another tenant: the same "not found" a missing tenant gets.
        mvc.perform(get("/ui/tenants/{id}", ACME).with(globexAdmin()))
                .andExpect(status().isNotFound())
                .andExpect(content().string(containsString("Not found - or not yours to see.")));
        // Operations pages are platform-only.
        mvc.perform(get("/ui/operations/outbox").with(acmeViewer())).andExpect(status().isForbidden());
        mvc.perform(get("/ui/tenants/new").with(support())).andExpect(status().isForbidden());
        mvc.perform(get("/ui/tenants/{id}/edit", ACME).with(globexAdmin())).andExpect(status().isForbidden());
    }

    @Test
    void formsRequireCsrfAndCreateTenantIsIdempotent() throws Exception {
        String code = ApiTestSupport.uniqueCode("UI");
        String key = UUID.randomUUID().toString();
        var form = post("/ui/tenants/new").with(admin())
                .param("idempotencyKey", key).param("version", "0").param("tenantCode", code).param("tenantName", "UI Tenant")
                .param("isolationMode", "SHARED").param("defaultLocale", "en-US").param("defaultCurrency", "USD")
                .param("timeZone", "UTC");

        mvc.perform(form).andExpect(status().isForbidden()); // no CSRF token

        String location = mvc.perform(form.with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("flash"))
                .andReturn().getResponse().getRedirectedUrl();
        assertThat(location).startsWith("/ui/tenants/");
        // Browser re-submit with the same hidden key: same tenant, no duplicate.
        mvc.perform(form.with(csrf())).andExpect(redirectedUrl(location));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE tenant_code = ?", Integer.class, code)).isEqualTo(1);
    }

    @Test
    void invalidFormIsRedisplayedWithFieldErrors() throws Exception {
        mvc.perform(post("/ui/tenants/new").with(admin()).with(csrf())
                        .param("idempotencyKey", UUID.randomUUID().toString()).param("tenantCode", "bad code")
                        .param("tenantName", "").param("isolationMode", "SHARED").param("defaultLocale", "en-US")
                        .param("defaultCurrency", "USD").param("timeZone", "UTC"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("is-invalid")));
    }

    @Test
    void lifecycleFromTheUiExplainsFailures() throws Exception {
        // INITECH has no subscription: SUSPEND is not even allowed in PENDING - the UI shows the reason.
        mvc.perform(post("/ui/tenants/{id}/lifecycle", INITECH).with(admin()).with(csrf())
                        .param("operation", "SUSPEND").param("idempotencyKey", UUID.randomUUID().toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flash", org.hamcrest.Matchers.hasToString(containsString("OPERATION_NOT_ALLOWED"))));
    }
}
