package com.rollingstone.scm.gateway.runtime;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.micrometer.core.instrument.MeterRegistry;

import com.rollingstone.scm.gateway.audit.AuditEvents;
import com.rollingstone.scm.gateway.common.web.CorrelationIdFilter;
import com.rollingstone.scm.gateway.model.GatewayRoute;
import com.rollingstone.scm.gateway.model.TenantGatewayConfig;

/**
 * Every proxied request passes these checks, in this order, against the tenant's PUBLISHED revision:
 * <ol>
 *   <li>tenant known, onboarded (has a published revision) and ACTIVE</li>
 *   <li>token issuer trusted by that tenant, with the audience the tenant requires</li>
 *   <li>a route matches method, path and host (first by route_order)</li>
 *   <li>the token's client (azp) is a registered, enabled API consumer of the tenant, granted this route</li>
 *   <li>network rules allow the caller's IP; a browser Origin is on the tenant's CORS list</li>
 *   <li>the token carries every scope the route requires</li>
 *   <li>the route's rate limit has a token left</li>
 * </ol>
 * Then the route's filters run and the request is forwarded. The upstream service validates the same token again and
 * applies its own roles - the gateway is an additional gate, never the only one.
 */
@Component
public class GatewayHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayHandler.class);
    private static final String TYPE_BASE = "https://errors.rollingstone-scm.example/gateway/";

    private final RuntimeRegistry registry;
    private final RateLimiter rateLimiter;
    private final AuditEvents audit;
    private final OAuth2AuthorizedClientManager authorizedClients;
    private final JwtDecoder sessionTokenDecoder;
    private final MeterRegistry meters;
    private final Clock clock;
    /** 429s are audited at most once per bucket per minute, so a flood cannot flood the audit trail. */
    private final Map<String, Instant> lastRateLimitAudit = new ConcurrentHashMap<>();

    public GatewayHandler(RuntimeRegistry registry, RateLimiter rateLimiter, AuditEvents audit,
                          OAuth2AuthorizedClientManager authorizedClients, JwtDecoder sessionTokenDecoder,
                          MeterRegistry meters, Clock clock) {
        this.registry = registry;
        this.rateLimiter = rateLimiter;
        this.audit = audit;
        this.authorizedClients = authorizedClients;
        this.sessionTokenDecoder = sessionTokenDecoder;
        this.meters = meters;
        this.clock = clock;
    }

    /** /api/** - the caller sent a bearer token, already verified (signature, expiry, trusted issuer) by Spring Security. */
    public ServerResponse bearer(ServerRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken jwt)) {
            return problem(request, 401, "AUTHENTICATION_REQUIRED", "A bearer access token is required", Map.of());
        }
        return handle(request, Caller.of(jwt.getToken()), GatewayRoute.AuthMode.JWT);
    }

    /** /bff/** - a browser with a gateway login session; the session's access token is relayed (never the cookie). */
    public ServerResponse session(ServerRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof OAuth2AuthenticationToken oauth)) {
            return problem(request, 401, "AUTHENTICATION_REQUIRED", "Sign in to the gateway first", Map.of());
        }
        OAuth2AuthorizedClient client = authorizedClients.authorize(OAuth2AuthorizeRequest
                .withClientRegistrationId(oauth.getAuthorizedClientRegistrationId()).principal(oauth)
                .attribute(HttpServletRequest.class.getName(), request.servletRequest()).build());
        if (client == null) {
            return problem(request, 401, "SESSION_EXPIRED", "The login session has expired; sign in again", Map.of());
        }
        Jwt token;
        try {
            token = sessionTokenDecoder.decode(client.getAccessToken().getTokenValue());
        } catch (JwtException e) {
            return problem(request, 401, "SESSION_EXPIRED", "The session's access token is no longer valid", Map.of());
        }
        return handle(request, Caller.of(token), GatewayRoute.AuthMode.OAUTH2_SESSION);
    }

    private ServerResponse handle(ServerRequest request, Caller caller, GatewayRoute.AuthMode mode) {
        String clientIp = request.servletRequest().getRemoteAddr();
        String tenantKey = caller.tenantId() != null ? caller.tenantId() : TenantGatewayConfig.PLATFORM_TENANT;
        CompiledTenant tenant = null;
        CompiledTenant.CompiledRoute route = null;
        try {
            tenant = tenant(tenantKey);
            Snapshot.Issuer issuer = tenant.trustedIssuer(caller.issuer(), caller.audiences())
                    .orElseThrow(() -> GatewayRejection.denied(401, "UNTRUSTED_ISSUER",
                            "Tenant " + tenantCodeOf(tenantKeyOf(caller)) + " does not accept tokens from this issuer "
                                    + "with this audience"));
            route = route(tenant, request, mode);
            Snapshot.Consumer consumer = tenant.consumer(issuer.id(), caller.clientId())
                    .orElseThrow(() -> GatewayRejection.denied(403, "UNKNOWN_CONSUMER",
                            "Client '" + caller.clientId() + "' is not a registered API consumer of this tenant"));
            if (!CompiledTenant.granted(consumer, route.route().id(), clock.instant())) {
                throw GatewayRejection.denied(403, "ROUTE_NOT_GRANTED",
                        "Client '" + caller.clientId() + "' is not granted route " + route.route().code());
            }
            if (!tenant.networkAllows(consumer.id(), clientIp)) {
                throw GatewayRejection.denied(403, "NETWORK_DENIED", "Calls from this network address are not allowed");
            }
            String origin = request.headers().firstHeader(HttpHeaders.ORIGIN);
            if (origin != null && !sameOrigin(request, origin) && !tenant.corsOriginAllowed(origin)) {
                throw GatewayRejection.denied(403, "CORS_ORIGIN_DENIED", "Browser origin " + origin + " is not allowed for this tenant");
            }
            List<String> missing = route.route().requiredScopes().stream().filter(s -> !caller.scopes().contains(s)).toList();
            if (!missing.isEmpty()) {
                throw GatewayRejection.denied(403, "INSUFFICIENT_SCOPE", "The token lacks required scope(s): " + String.join(" ", missing));
            }
            rateLimit(tenant, route, caller, clientIp);

            ServerRequest forward = prepare(request, route, caller, mode);
            ServerResponse response = route.handler().handle(forward);
            count(tenant, route, "forwarded");
            return response;
        } catch (GatewayRejection r) {
            if (r.audited()) {
                auditDenial(tenant != null ? tenant.tenantId() : tenantKeyOf(caller), route, request, caller, clientIp, r);
            }
            count(tenant, route, r.errorCode());
            return problem(request, r.status(), r.errorCode(), r.getMessage(), r.headers());
        } catch (Exception e) {
            GatewayRejection mapped = upstreamFailure(e);
            log.warn("{} {} -> {} ({})", request.method(), request.path(), mapped.errorCode(), rootMessage(e));
            count(tenant, route, mapped.errorCode());
            return problem(request, mapped.status(), mapped.errorCode(), mapped.getMessage(), mapped.headers());
        }
    }

    private CompiledTenant tenant(String tenantKey) {
        if (!isUuid(tenantKey)) {
            throw GatewayRejection.denied(403, "TENANT_NOT_ONBOARDED", "The token's tenant_id is not a tenant id");
        }
        CompiledTenant t = registry.tenant(tenantKey);
        if (t == null || !t.onboarded()) {
            throw GatewayRejection.denied(403, "TENANT_NOT_ONBOARDED", "This tenant has no published gateway configuration");
        }
        return switch (t.status()) {
            case ACTIVE -> t;
            case SUSPENDED -> throw GatewayRejection.denied(403, "TENANT_SUSPENDED", "Tenant " + t.tenantCode() + " is suspended");
            case DISABLED -> throw GatewayRejection.denied(403, "TENANT_DISABLED", "Tenant " + t.tenantCode() + " is disabled");
        };
    }

    private CompiledTenant.CompiledRoute route(CompiledTenant tenant, ServerRequest request, GatewayRoute.AuthMode mode) {
        String path = request.path();
        String host = request.servletRequest().getServerName();
        String method = request.method().name();
        boolean pathMatched = false;
        for (CompiledTenant.CompiledRoute r : tenant.routes()) {
            if (!r.route().authMode().equals(mode.name()) || !r.pathMatches(path) || !r.hostMatches(host)) {
                continue;
            }
            if (r.methodAllowed(method)) {
                return r;
            }
            pathMatched = true;
        }
        if (pathMatched) {
            throw GatewayRejection.denied(405, "METHOD_NOT_ALLOWED", method + " is not allowed on " + path);
        }
        throw GatewayRejection.denied(404, "ROUTE_NOT_FOUND", "No route of tenant " + tenant.tenantCode() + " matches " + method + " " + path);
    }

    private void rateLimit(CompiledTenant tenant, CompiledTenant.CompiledRoute route, Caller caller, String clientIp) {
        Long policyId = route.route().rateLimitPolicyId();
        Snapshot.RateLimit policy = policyId == null ? null : tenant.rateLimits().get(policyId);
        if (policy == null) {
            return;
        }
        String keyValue = switch (policy.keyStrategy()) {
            case "TENANT" -> tenant.tenantId();
            case "SUBJECT" -> caller.subject();
            case "IP" -> clientIp;
            default -> caller.clientId();
        };
        String bucket = tenant.tenantId() + "|" + policy.id() + "|" + policy.requestsPerSecond() + "/" + policy.burstCapacity()
                + "|" + keyValue;
        RateLimiter.Decision d = rateLimiter.tryAcquire(bucket, policy.requestsPerSecond(), policy.burstCapacity());
        if (!d.allowed()) {
            Instant now = clock.instant();
            Instant last = lastRateLimitAudit.get(bucket);
            boolean auditIt = last == null || last.isBefore(now.minusSeconds(60));
            if (auditIt) {
                lastRateLimitAudit.put(bucket, now);
            }
            throw new GatewayRejection(429, "RATE_LIMITED", "Rate limit " + policy.code() + " exceeded ("
                    + policy.requestsPerSecond() + "/s, burst " + policy.burstCapacity() + ")", auditIt,
                    Map.of(HttpHeaders.RETRY_AFTER, String.valueOf(d.retryAfterSeconds())));
        }
    }

    /** What the upstream receives: correlation id always; for browser sessions the bearer token instead of the cookie. */
    private static ServerRequest prepare(ServerRequest request, CompiledTenant.CompiledRoute route, Caller caller,
                                         GatewayRoute.AuthMode mode) {
        ServerRequest.Builder b = ServerRequest.from(request)
                .headers(h -> h.set(CorrelationIdFilter.HEADER, CorrelationIdFilter.current()));
        if (mode == GatewayRoute.AuthMode.OAUTH2_SESSION) {
            b.headers(h -> {
                h.remove(HttpHeaders.COOKIE);
                h.remove("X-XSRF-TOKEN");
                h.remove("X-CSRF-TOKEN");
                if (route.route().tokenRelay()) {
                    h.setBearerAuth(caller.tokenValue());
                } else {
                    h.remove(HttpHeaders.AUTHORIZATION);
                }
            });
        }
        ServerRequest built = b.build();
        request.attributes().forEach(built.attributes()::putIfAbsent);
        return built;
    }

    private static GatewayRejection upstreamFailure(Exception e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof CallNotPermittedException) {
                return new GatewayRejection(503, "CIRCUIT_OPEN", "The service is failing; the gateway stopped calling it for a while",
                        false, Map.of(HttpHeaders.RETRY_AFTER, "30"));
            }
            if (t instanceof ResponseStatusException rse && rse.getStatusCode().value() == 413) {
                return GatewayRejection.upstream(413, "REQUEST_TOO_LARGE", "The request body exceeds this route's size limit");
            }
            if (t instanceof HttpConnectTimeoutException || t instanceof ConnectException) {
                return GatewayRejection.upstream(502, "UPSTREAM_UNAVAILABLE", "The service behind this route is not reachable");
            }
            if (t instanceof HttpTimeoutException || t instanceof SocketTimeoutException) {
                return GatewayRejection.upstream(504, "UPSTREAM_TIMEOUT", "The service behind this route did not answer in time");
            }
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof IOException || t instanceof UncheckedIOException) {
                return GatewayRejection.upstream(502, "UPSTREAM_ERROR", "The call to the service behind this route failed");
            }
        }
        log.error("Unexpected gateway failure", e);
        return GatewayRejection.upstream(500, "INTERNAL_ERROR", "An unexpected error occurred. Quote the correlationId.");
    }

    private void auditDenial(String tenantId, CompiledTenant.CompiledRoute route, ServerRequest request, Caller caller,
                             String clientIp, GatewayRejection r) {
        try {
            audit.denial(new AuditEvents.Denial(isUuid(tenantId) ? tenantId : null, r.errorCode(), r.status(),
                    request.method().name(), request.path(), route == null ? null : route.route().code(), clientIp,
                    request.headers().firstHeader(HttpHeaders.USER_AGENT), caller.toActor(), caller.scopes()));
        } catch (RuntimeException e) {
            log.error("Could not record the audit event for a refused request ({})", r.errorCode(), e);
        }
    }

    private void count(CompiledTenant tenant, CompiledTenant.CompiledRoute route, String outcome) {
        meters.counter("scm.gateway.requests", "tenant", tenant == null ? "unknown" : tenant.tenantCode(),
                "route", route == null ? "none" : route.route().code(), "outcome", outcome).increment();
    }

    static ServerResponse problem(ServerRequest request, int status, String code, String detail, Map<String, String> headers) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(status), detail);
        pd.setType(URI.create(TYPE_BASE + code.toLowerCase().replace('_', '-')));
        pd.setTitle(HttpStatus.valueOf(status).getReasonPhrase());
        pd.setInstance(URI.create(request.path()));
        pd.setProperty("errorCode", code);
        pd.setProperty("correlationId", CorrelationIdFilter.current());
        pd.setProperty("timestamp", Instant.now().toString());
        ServerResponse.BodyBuilder b = ServerResponse.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        headers.forEach(b::header);
        if (status == 401) {
            b.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"rollingstone-scm\"");
        }
        return b.body(pd);
    }

    private static boolean sameOrigin(ServerRequest request, String origin) {
        HttpServletRequest r = request.servletRequest();
        int port = r.getServerPort();
        boolean defaultPort = ("http".equals(r.getScheme()) && port == 80) || ("https".equals(r.getScheme()) && port == 443);
        String own = r.getScheme() + "://" + r.getServerName() + (defaultPort ? "" : ":" + port);
        return own.equalsIgnoreCase(origin);
    }

    private String tenantKeyOf(Caller caller) {
        return caller.tenantId() != null ? caller.tenantId() : TenantGatewayConfig.PLATFORM_TENANT;
    }

    private String tenantCodeOf(String tenantId) {
        return Optional.ofNullable(registry.tenant(tenantId)).map(CompiledTenant::tenantCode).orElse(tenantId);
    }

    private static boolean isUuid(String s) {
        if (s == null) {
            return false;
        }
        try {
            return UUID.fromString(s).toString().equalsIgnoreCase(s);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }
}
