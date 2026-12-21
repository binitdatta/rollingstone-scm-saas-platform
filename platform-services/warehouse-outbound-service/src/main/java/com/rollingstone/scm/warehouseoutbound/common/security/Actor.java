package com.rollingstone.scm.warehouseoutbound.common.security;

import java.util.Set;

/**
 * The authenticated caller, independent of how they authenticated (browser OIDC session or bearer JWT).
 *
 * @param issuer        token issuer (Keycloak realm URL)
 * @param subject       stable subject id ({@code sub}); never the username, which can change
 * @param displayName   human-friendly name for audit columns and the navbar
 * @param clientId      OAuth2 client that obtained the token ({@code azp})
 * @param actorType     USER, SERVICE or AI_AGENT
 * @param roles         Spring role names without the ROLE_ prefix, e.g. PLATFORM_ADMIN
 * @param tenantId      tenant public UUID from the {@code tenant_id} claim; null for platform staff
 */
public record Actor(String issuer, String subject, String displayName, String clientId, ActorType actorType,
                    Set<String> roles, String tenantId, String username) {

    /** Without a username (tests, the system actor): the display name stands in for it. */
    public Actor(String issuer, String subject, String displayName, String clientId, ActorType actorType, Set<String> roles, String tenantId) {
        this(issuer, subject, displayName, clientId, actorType, roles, tenantId, displayName);
    }

    public enum ActorType { USER, SERVICE, AI_AGENT, SYSTEM }

    public static final Actor SYSTEM = new Actor("urn:rollingstone-scm:system", "warehouse-outbound-service",
            "warehouse-outbound-service", null, ActorType.SYSTEM, Set.of(), null);

    public boolean hasRole(String role) {
        return roles.contains(role);
    }

    /** Users without a tenant who may look at every tenant's orders (support, platform data stewards). */
    public boolean isPlatformStaff() {
        return tenantId == null && (hasRole(Roles.PLATFORM_ADMIN) || hasRole(Roles.PLATFORM_SUPPORT)
                || hasRole(Roles.MDM_DATA_STEWARD) || hasRole(Roles.MDM_APPROVER));
    }

    /** A trusted service (warehouse-outbound-service): no tenant, a service account with scm-integration. */
    public boolean isIntegration() {
        return tenantId == null && actorType == ActorType.SERVICE && hasRole(Roles.SCM_INTEGRATION);
    }

    /** True when this actor wrote {@code auditName} (created_by / updated_by contain the subject in brackets). */
    public boolean wrote(String auditName) {
        return auditName != null && subject != null && auditName.endsWith("(" + subject + ")");
    }

    /**
     * Who does warehouse work: the Keycloak username (pick work is assigned to it); for the trusted path, the person
     * the service acts for.
     */
    public String worker() {
        return username != null ? username : subject;
    }

    /** Value written to created_by / updated_by / requested_by columns. */
    public String auditName() {
        return displayName + " (" + subject + ")";
    }
}
