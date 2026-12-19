package com.rollingstone.scm.purchaseorder.common.security;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Resolves the {@link Actor} for the current thread from either a bearer JWT (REST API) or an OIDC login
 * session (Thymeleaf UI). Background workers run as {@link Actor#SYSTEM}.
 */
@Component
public class CurrentActor {

    public Actor get() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return Actor.SYSTEM;
        }
        Set<String> roles = auth.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                .filter(a -> a.startsWith("ROLE_")).map(a -> a.substring(5)).collect(Collectors.toUnmodifiableSet());
        Object principal = auth.getPrincipal();
        if (principal instanceof Jwt jwt) {
            return fromClaims(jwt.getClaims(), roles);
        }
        if (principal instanceof OidcUser oidc) {
            return fromClaims(oidc.getClaims(), roles);
        }
        return new Actor("unknown", auth.getName(), auth.getName(), null, Actor.ActorType.USER, roles, null);
    }

    private static Actor fromClaims(Map<String, Object> claims, Set<String> roles) {
        String subject = str(claims.get("sub"));
        String issuer = str(claims.get("iss"));
        String clientId = str(claims.get("azp"));
        String username = str(claims.get("preferred_username"));
        // Keycloak puts client_id only into service-account tokens (scope service_account); the trusted integration
        // clients carry no profile scope, so they have no preferred_username to recognise them by
        boolean integration = claims.containsKey("client_id") && claims.get("tenant_id") == null && roles.contains(Roles.SCM_INTEGRATION);
        boolean serviceAccount = username != null && username.startsWith("service-account-") || integration;
        Actor.ActorType type = roles.contains("AI_AGENT") ? Actor.ActorType.AI_AGENT
                : serviceAccount ? Actor.ActorType.SERVICE : Actor.ActorType.USER;
        String name = str(claims.get("name"));
        String display = name != null ? name : username != null ? username : clientId != null ? clientId : subject;
        String tenantId = str(claims.get("tenant_id"));
        if (type == Actor.ActorType.SERVICE && tenantId == null && roles.contains(Roles.SCM_INTEGRATION)) {
            String who = onBehalfOf();
            if (who != null) {
                display = display + " for " + who; // audit: which person the trusted service acted for
            }
        }
        return new Actor(issuer, subject, display, clientId, type, roles, tenantId);
    }

    /** Header a trusted service sends with the person it acts for (their audit name); ignored for everyone else. */
    public static final String ON_BEHALF_OF = "X-On-Behalf-Of";

    private static String onBehalfOf() {
        if (!(org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes sra)) {
            return null;
        }
        String v = sra.getRequest().getHeader(ON_BEHALF_OF);
        if (v == null || v.isBlank()) {
            return null;
        }
        v = v.replaceAll("\\p{Cntrl}", "").trim();
        return v.length() > 100 ? v.substring(0, 100) : v;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
