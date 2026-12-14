package com.rollingstone.scm.gateway.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import jakarta.persistence.CascadeType;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.springframework.data.jpa.repository.JpaRepository;

/** A tenant's route: which requests (method, path, host) go to which upstream, under which policies. */
@Entity
@Table(name = "gateway_route")
public class GatewayRoute {

    public enum AuthMode { JWT, OAUTH2_SESSION }

    public enum Method { GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "route_id")
    private Long routeId;

    @Column(name = "tenant_id", nullable = false, columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Column(name = "service_id", nullable = false)
    private Long serviceId;

    @Column(name = "route_code", nullable = false, length = 128)
    private String routeCode;

    @Column(name = "path_pattern", nullable = false, length = 512)
    private String pathPattern;

    @Column(name = "host_pattern", length = 255)
    private String hostPattern;

    @Column(name = "route_order", nullable = false)
    private Integer routeOrder;

    @Enumerated(EnumType.STRING)
    @Column(name = "auth_mode", nullable = false)
    private AuthMode authMode;

    @Column(name = "token_relay", nullable = false)
    private boolean tokenRelay;

    @Column(name = "rate_limit_policy_id")
    private Long rateLimitPolicyId;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false, insertable = false, updatable = false)
    private Instant updatedAt;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "route_http_method", joinColumns = @JoinColumn(name = "route_id"))
    @Enumerated(EnumType.STRING)
    @Column(name = "http_method", nullable = false)
    private Set<Method> methods = new LinkedHashSet<>();

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "route_required_scope", joinColumns = @JoinColumn(name = "route_id"))
    @Column(name = "scope_name", nullable = false, length = 128)
    private Set<String> requiredScopes = new LinkedHashSet<>();

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @JoinColumn(name = "route_id", nullable = false, updatable = false)
    @OrderBy("filterOrder ASC")
    private List<RouteFilter> filters = new ArrayList<>();

    protected GatewayRoute() {
    }

    public GatewayRoute(String tenantId, Long serviceId, String routeCode) {
        this.tenantId = tenantId;
        this.serviceId = serviceId;
        this.routeCode = routeCode;
        this.authMode = AuthMode.JWT;
        this.routeOrder = 0;
        this.enabled = false;
    }

    public void update(Long serviceId, String pathPattern, String hostPattern, int routeOrder, AuthMode authMode,
                       boolean tokenRelay, Long rateLimitPolicyId, boolean enabled, Set<Method> methods, Set<String> scopes) {
        this.serviceId = serviceId;
        this.pathPattern = pathPattern;
        this.hostPattern = hostPattern;
        this.routeOrder = routeOrder;
        this.authMode = authMode;
        this.tokenRelay = tokenRelay;
        this.rateLimitPolicyId = rateLimitPolicyId;
        this.enabled = enabled;
        this.methods.clear();
        this.methods.addAll(methods);
        this.requiredScopes.clear();
        this.requiredScopes.addAll(scopes);
    }

    /** Step 1 of replacing the filter chain; flush before {@link #addFilters} (UNIQUE(route_id, filter_order)). */
    public void clearFilters() {
        this.filters.clear();
    }

    public void addFilters(List<RouteFilter> newFilters) {
        this.filters.addAll(newFilters);
    }

    public Long getRouteId() { return routeId; }
    public String getTenantId() { return tenantId; }
    public Long getServiceId() { return serviceId; }
    public String getRouteCode() { return routeCode; }
    public String getPathPattern() { return pathPattern; }
    public String getHostPattern() { return hostPattern; }
    public int getRouteOrder() { return routeOrder; }
    public AuthMode getAuthMode() { return authMode; }
    public boolean isTokenRelay() { return tokenRelay; }
    public Long getRateLimitPolicyId() { return rateLimitPolicyId; }
    public boolean isEnabled() { return enabled; }
    /** Not a bean getter on purpose: Spring Data reads the version field itself to tell new rows (null) from existing ones. */
    public long version() { return rowVersion == null ? 0 : rowVersion; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Set<Method> getMethods() { return methods; }
    public Set<String> getRequiredScopes() { return requiredScopes; }
    public List<RouteFilter> getFilters() { return filters; }

    public interface Repository extends JpaRepository<GatewayRoute, Long> {
        List<GatewayRoute> findByTenantIdOrderByRouteOrderAscRouteCodeAsc(String tenantId);

        Optional<GatewayRoute> findByTenantIdAndRouteCode(String tenantId, String routeCode);

        boolean existsByTenantIdAndRouteCode(String tenantId, String routeCode);
    }
}
