package com.rollingstone.scm.platform.support;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.List;
import java.util.UUID;

import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.rollingstone.scm.platform.common.security.Roles;

/** Tokens shaped exactly like the ones Keycloak issues for the rollingstone-scm realm. */
public final class ApiTestSupport {

    public static final String ISSUER = "http://localhost:8080/realms/rollingstone-scm";
    public static final String ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    public static final String GLOBEX = "3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f";
    public static final String INITECH = "9a1b2c3d-4e5f-4a6b-8c7d-8e9f0a1b2c3d";
    public static final String ACME_US_ORG = "a3b2c5d4-3e6a-4b8c-9d0f-2a3b4c5d6e7f";
    public static final String ACME_GROUP_ORG = "d1f0a3b2-1c4e-4f6a-9b8d-0e1f2a3b4c5d";

    private ApiTestSupport() {
    }

    public static RequestPostProcessor token(String username, String tenantId, String... keycloakRoles) {
        List<String> roles = List.of(keycloakRoles);
        return jwt().jwt(j -> {
            j.subject(UUID.nameUUIDFromBytes(username.getBytes()).toString())
                    .issuer(ISSUER)
                    .audience(List.of("scm-platform-service"))
                    .claim("azp", "scm-test-client")
                    .claim("preferred_username", username)
                    .claim("roles", roles);
            if (tenantId != null) {
                j.claim("tenant_id", tenantId);
            }
        }).authorities(Roles.toAuthorities(roles));
    }

    public static RequestPostProcessor platformAdmin() {
        return token("platform.admin", null, "platform-admin");
    }

    public static RequestPostProcessor platformSupport() {
        return token("platform.support", null, "platform-support");
    }

    public static RequestPostProcessor acmeAdmin() {
        return token("acme.admin", ACME, "tenant-admin");
    }

    public static RequestPostProcessor acmeViewer() {
        return token("acme.viewer", ACME, "tenant-viewer");
    }

    public static RequestPostProcessor globexAdmin() {
        return token("globex.admin", GLOBEX, "tenant-admin");
    }

    /** Authenticated, but holds no role this service recognises (e.g. a WMS operator). */
    public static RequestPostProcessor unrelatedUser() {
        return token("wms.operator", ACME, "warehouse-operator");
    }

    public static String uniqueCode(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }
}
