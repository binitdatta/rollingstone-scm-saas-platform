package com.rollingstone.scm.gateway.management;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.rollingstone.scm.gateway.model.ApiConsumer;
import com.rollingstone.scm.gateway.model.GatewayRoute;
import com.rollingstone.scm.gateway.model.NetworkAccessRule;
import com.rollingstone.scm.gateway.model.RateLimitPolicy;
import com.rollingstone.scm.gateway.model.RouteFilter;
import com.rollingstone.scm.gateway.model.TenantGatewayConfig;

/** Request and response bodies of the management API (/gateway/api/v1). */
public final class ManagementDtos {

    private ManagementDtos() {
    }

    public static final String CODE = "^[a-z0-9][a-z0-9-]{1,62}[a-z0-9]$";

    // ---------- views ----------

    public record TenantSummary(String tenantId, String tenantCode, TenantGatewayConfig.Status status, long liveRevision,
                                long latestRevision, String latestRevisionStatus, boolean platformScope, Instant updatedAt) {
    }

    public record IssuerView(long id, String issuerUri, String audience, boolean enabled) {
    }

    public record PolicyView(long id, String code, RateLimitPolicy.KeyStrategy keyStrategy, int requestsPerSecond,
                             int burstCapacity, boolean enabled) {
    }

    public record FilterView(int order, RouteFilter.Type type, Map<String, Object> config) {
    }

    public record RouteView(long id, String code, long serviceId, String serviceCode, String pathPattern, String hostPattern,
                            int order, GatewayRoute.AuthMode authMode, boolean tokenRelay, String rateLimitPolicyCode,
                            boolean enabled, List<String> methods, List<String> requiredScopes, List<FilterView> filters,
                            long rowVersion, Instant updatedAt) {
    }

    public record GrantView(long routeId, String routeCode, Instant grantedAt, Instant expiresAt) {
    }

    public record ConsumerView(long id, long issuerId, String clientId, String name, ApiConsumer.Type type, boolean enabled,
                               String credentialSecretRef, List<GrantView> grants, long rowVersion) {
    }

    public record NetworkRuleView(long id, Long consumerId, String cidr, NetworkAccessRule.Action action, int priority,
                                  boolean enabled) {
    }

    public record CorsView(long id, String origin, List<String> methods, List<String> headers, boolean allowCredentials,
                           int maxAgeSeconds) {
    }

    /** The editable working copy, plus whether it differs from what is live. */
    public record TenantDetail(TenantSummary tenant, boolean workingCopyDiffersFromLive, List<IssuerView> issuers,
                               List<PolicyView> rateLimitPolicies, List<RouteView> routes, List<ConsumerView> consumers,
                               List<NetworkRuleView> networkRules, List<CorsView> corsPolicies) {
    }

    public record RevisionView(long revisionNo, String status, String createdBy, Instant createdAt, String approvedBy,
                               Instant publishedAt, boolean live, Object snapshot) {
    }

    public record UpstreamView(long id, String code, String name, String targetUri, int connectTimeoutMs,
                               int responseTimeoutMs, boolean enabled, long rowVersion) {
    }

    // ---------- commands ----------

    public record IssuerRequest(
            @NotBlank @Size(max = 768) @Pattern(regexp = "^https?://\\S+$", message = "must be an http(s) URL") String issuerUri,
            @NotBlank @Size(max = 255) String audience) {
    }

    public record EnabledRequest(@NotNull Boolean enabled) {
    }

    public record PolicyRequest(@NotNull RateLimitPolicy.KeyStrategy keyStrategy,
                                @NotNull @Min(1) @Max(100000) Integer requestsPerSecond,
                                @NotNull @Min(1) @Max(1000000) Integer burstCapacity,
                                @NotNull Boolean enabled) {
    }

    public record FilterRequest(@NotNull RouteFilter.Type type, @NotNull Map<String, Object> config) {
    }

    public record RouteRequest(
            @NotBlank @Pattern(regexp = CODE, message = "lower-case letters, digits and '-' (3-64)") String serviceCode,
            @NotBlank @Size(max = 512) String pathPattern,
            @Size(max = 255) String hostPattern,
            @NotNull @Min(0) @Max(100000) Integer order,
            @NotNull GatewayRoute.AuthMode authMode,
            boolean tokenRelay,
            String rateLimitPolicyCode,
            @NotNull Boolean enabled,
            List<GatewayRoute.Method> methods,
            List<@Pattern(regexp = "^[\\x21\\x23-\\x5B\\x5D-\\x7E]{1,128}$", message = "invalid scope name") String> requiredScopes,
            @Size(max = 20) List<@Valid FilterRequest> filters) {
    }

    public record ConsumerRequest(
            @NotNull Long issuerId,
            @NotBlank @Size(max = 255) String clientId,
            @NotBlank @Size(max = 200) String name,
            @NotNull ApiConsumer.Type type,
            @Size(max = 512) @Pattern(regexp = "^[^\\s]*$", message = "a reference such as vault:kv/scm/..., never the secret") String credentialSecretRef,
            @NotNull Boolean enabled) {
    }

    public record ConsumerUpdateRequest(
            @NotBlank @Size(max = 200) String name,
            @NotNull ApiConsumer.Type type,
            @Size(max = 512) String credentialSecretRef,
            @NotNull Boolean enabled) {
    }

    public record GrantRequest(@NotBlank String routeCode, Instant expiresAt) {
    }

    public record GrantsRequest(@NotNull @Size(max = 500) List<@Valid GrantRequest> grants) {
    }

    public record NetworkRuleRequest(Long consumerId, @NotBlank @Size(max = 64) String cidr,
                                     @NotNull NetworkAccessRule.Action action, @NotNull @Min(-100000) @Max(100000) Integer priority) {
    }

    public record CorsRequest(
            @NotBlank @Size(max = 512) @Pattern(regexp = "^https?://[A-Za-z0-9.-]+(:\\d{1,5})?$",
                    message = "must be an origin: scheme://host[:port], no path") String origin,
            @NotNull @Size(min = 1, max = 7) List<GatewayRoute.Method> methods,
            @NotNull @Size(max = 30) List<@Pattern(regexp = "^[A-Za-z0-9-]{1,64}$") String> headers,
            boolean allowCredentials,
            @NotNull @Min(0) @Max(86400) Integer maxAgeSeconds) {
    }

    public record DecisionRequest(@Size(max = 500) String comment) {
    }

    public record UpstreamRequest(
            @NotBlank @Size(max = 150) String name,
            @NotBlank @Size(max = 512) @Pattern(regexp = "^https?://[A-Za-z0-9.-]+(:\\d{1,5})?/?$",
                    message = "must be scheme://host[:port]") String targetUri,
            @NotNull @Min(100) @Max(60000) Integer connectTimeoutMs,
            @NotNull @Min(100) @Max(300000) Integer responseTimeoutMs,
            @NotNull Boolean enabled) {
    }
}
