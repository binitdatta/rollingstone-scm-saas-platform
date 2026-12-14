package com.rollingstone.scm.audit.common.security;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * Keycloak realm roles relevant to the audit service and the SpEL expressions used in {@code @PreAuthorize}.
 * A role such as {@code security-admin} becomes the Spring authority {@code ROLE_SECURITY_ADMIN}.
 *
 * <table>
 *   <caption>Authorization matrix (G = global when the token has no tenant_id, T = own tenant only)</caption>
 *   <tr><th>Capability</th><th>auditor</th><th>security-admin</th><th>platform-admin</th><th>tenant-admin</th><th>platform-support</th><th>audit-writer</th></tr>
 *   <tr><td>Search / read audit events</td><td>G/T</td><td>G</td><td>G</td><td>T</td><td>-</td><td>-</td></tr>
 *   <tr><td>See RESTRICTED events</td><td>yes</td><td>yes</td><td>-</td><td>-</td><td>-</td><td>-</td></tr>
 *   <tr><td>Evidence exports</td><td>G/T</td><td>G</td><td>G</td><td>-</td><td>-</td><td>-</td></tr>
 *   <tr><td>Retention policies, legal holds (write)</td><td>-</td><td>G</td><td>G</td><td>-</td><td>-</td><td>-</td></tr>
 *   <tr><td>Ingestion monitor (read)</td><td>-</td><td>G</td><td>G</td><td>-</td><td>G</td><td>-</td></tr>
 *   <tr><td>Retry / discard failed ingestion</td><td>-</td><td>G</td><td>G</td><td>-</td><td>-</td><td>-</td></tr>
 *   <tr><td>Write audit events over REST</td><td>-</td><td>-</td><td>-</td><td>-</td><td>-</td><td>yes</td></tr>
 * </table>
 *
 * <p>platform-support and tenant-viewer deliberately cannot read the audit trail: least privilege. Support staff
 * operate the pipeline (ingestion monitor) without reading the evidence that flows through it.</p>
 */
public final class Roles {

    public static final String PLATFORM_ADMIN = "PLATFORM_ADMIN";
    public static final String PLATFORM_SUPPORT = "PLATFORM_SUPPORT";
    public static final String SECURITY_ADMIN = "SECURITY_ADMIN";
    public static final String AUDITOR = "AUDITOR";
    public static final String TENANT_ADMIN = "TENANT_ADMIN";
    public static final String TENANT_VIEWER = "TENANT_VIEWER";
    public static final String AUDIT_WRITER = "AUDIT_WRITER";

    public static final String CAN_READ_AUDIT = "hasAnyRole('AUDITOR','SECURITY_ADMIN','PLATFORM_ADMIN','TENANT_ADMIN')";
    public static final String CAN_EXPORT = "hasAnyRole('AUDITOR','SECURITY_ADMIN','PLATFORM_ADMIN')";
    public static final String CAN_GOVERN = "hasAnyRole('SECURITY_ADMIN','PLATFORM_ADMIN')";
    public static final String CAN_VIEW_INGESTION = "hasAnyRole('SECURITY_ADMIN','PLATFORM_ADMIN','PLATFORM_SUPPORT')";
    public static final String CAN_OPERATE_INGESTION = "hasAnyRole('SECURITY_ADMIN','PLATFORM_ADMIN')";
    public static final String CAN_WRITE_AUDIT = "hasRole('AUDIT_WRITER')";

    private Roles() {
    }

    public static Collection<GrantedAuthority> toAuthorities(Collection<String> keycloakRoles) {
        if (keycloakRoles == null) {
            return List.of();
        }
        return keycloakRoles.stream()
                .map(r -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + r.toUpperCase(Locale.ROOT).replace('-', '_')))
                .toList();
    }
}
