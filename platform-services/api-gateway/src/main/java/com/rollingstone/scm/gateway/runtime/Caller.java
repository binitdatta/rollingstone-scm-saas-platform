package com.rollingstone.scm.gateway.runtime;

import java.util.List;
import java.util.Map;

import org.springframework.security.oauth2.jwt.Jwt;

import com.rollingstone.scm.gateway.common.security.Actor;

/** The validated access token of a proxied request, reduced to what the gateway decides on. */
public record Caller(String issuer, String subject, String clientId, String tenantId, List<String> audiences,
                     List<String> scopes, String username, String tokenValue) {

    public static Caller of(Jwt jwt) {
        Map<String, Object> c = jwt.getClaims();
        String scope = jwt.getClaimAsString("scope");
        return new Caller(jwt.getIssuer() == null ? null : jwt.getIssuer().toString(), jwt.getSubject(),
                str(c.get("azp")), str(c.get("tenant_id")), jwt.getAudience() == null ? List.of() : jwt.getAudience(),
                scope == null || scope.isBlank() ? List.of() : List.of(scope.trim().split("\\s+")),
                str(c.get("preferred_username")), jwt.getTokenValue());
    }

    public Actor toActor() {
        boolean service = username != null && username.startsWith("service-account-");
        return new Actor(issuer, subject, username != null ? username : subject, clientId,
                service ? Actor.ActorType.SERVICE : Actor.ActorType.USER, java.util.Set.of(), tenantId);
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
