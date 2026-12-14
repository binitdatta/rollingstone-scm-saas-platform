package com.rollingstone.scm.platform.identity;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.security.CurrentActor;
import com.rollingstone.scm.platform.common.security.Roles;
import com.rollingstone.scm.platform.common.web.ETags;
import com.rollingstone.scm.platform.identity.IdentityRepositories.PrincipalOrganizationAccessRepository;
import com.rollingstone.scm.platform.identity.IdentityRepositories.TenantIdentityProviderRepository;
import com.rollingstone.scm.platform.identity.IdentityRepositories.TenantPrincipalRepository;
import com.rollingstone.scm.platform.organization.Organization;
import com.rollingstone.scm.platform.organization.OrganizationRepositories.OrganizationRepository;
import com.rollingstone.scm.platform.outbox.OutboxWriter;
import com.rollingstone.scm.platform.tenant.Tenant;
import com.rollingstone.scm.platform.tenant.TenantScope;

/**
 * Which identity providers a tenant trusts (SaaS-009), the principals known to the platform, and which
 * organizations each principal may act for (MDM-005). Trusting a new issuer is a platform-admin decision; tenant
 * admins manage their own principals and their organization access.
 */
@Service
@Transactional(readOnly = true)
public class IdentityService {

    public record IdentityProviderRequest(@NotBlank @Size(max = 768) String issuerUri, @Size(max = 128) String realmName,
                                          @NotNull TenantIdentityProvider.ProviderType providerType,
                                          @NotBlank @Size(max = 255) String expectedAudience,
                                          @NotBlank @Size(max = 128) String tenantClaimName, @NotNull Boolean enabled) {
    }

    public record IdentityProviderResponse(long identityProviderId, String issuerUri, String realmName,
                                           TenantIdentityProvider.ProviderType providerType, String expectedAudience,
                                           String tenantClaimName, boolean enabled, Instant createdAt, long version) {
    }

    public record CreatePrincipalRequest(@NotBlank @Size(max = 768) String issuerUri, @NotBlank @Size(max = 255) String subjectId,
                                         @NotNull TenantPrincipal.PrincipalType principalType,
                                         @Size(max = 200) String displayName) {
    }

    public record UpdatePrincipalRequest(@Size(max = 200) String displayName, @NotNull TenantPrincipal.PrincipalType principalType,
                                         @NotNull Boolean enabled) {
    }

    public record OrganizationAccessRequest(Instant expiresAt) {
    }

    public record OrganizationAccessResponse(String organizationId, String organizationCode, String grantedBy,
                                             Instant grantedAt, Instant expiresAt, boolean active) {
    }

    public record PrincipalResponse(long principalId, String issuerUri, String subjectId,
                                    TenantPrincipal.PrincipalType principalType, String displayName, boolean enabled,
                                    Instant createdAt, List<OrganizationAccessResponse> organizationAccess) {
    }

    private final TenantIdentityProviderRepository providers;
    private final TenantPrincipalRepository principals;
    private final PrincipalOrganizationAccessRepository access;
    private final OrganizationRepository organizations;
    private final TenantScope scope;
    private final CurrentActor currentActor;
    private final OutboxWriter outbox;
    private final Clock clock;

    public IdentityService(TenantIdentityProviderRepository providers, TenantPrincipalRepository principals,
                           PrincipalOrganizationAccessRepository access, OrganizationRepository organizations,
                           TenantScope scope, CurrentActor currentActor, OutboxWriter outbox, Clock clock) {
        this.providers = providers;
        this.principals = principals;
        this.access = access;
        this.organizations = organizations;
        this.scope = scope;
        this.currentActor = currentActor;
        this.outbox = outbox;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ identity providers

    @PreAuthorize(Roles.CAN_READ)
    public List<IdentityProviderResponse> listProviders(String tenantPublicId) {
        Tenant tenant = scope.require(tenantPublicId);
        return providers.findByTenantIdOrderById(tenant.getId()).stream().map(IdentityService::toResponse).toList();
    }

    @PreAuthorize(Roles.CAN_READ)
    public IdentityProviderResponse getProvider(String tenantPublicId, long id) {
        Tenant tenant = scope.require(tenantPublicId);
        return toResponse(findProvider(tenant, id));
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public IdentityProviderResponse createProvider(String tenantPublicId, IdentityProviderRequest r) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        validateIssuer(r.issuerUri());
        TenantIdentityProvider p = providers.saveAndFlush(new TenantIdentityProvider(tenant.getId(), r.issuerUri(), r.realmName(),
                r.providerType(), r.expectedAudience(), r.tenantClaimName(), r.enabled()));
        publishProvider(tenant, p, "TenantIdentityProviderRegistered");
        return toResponse(p);
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public IdentityProviderResponse updateProvider(String tenantPublicId, long id, IdentityProviderRequest r, long expectedVersion) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        TenantIdentityProvider p = findProvider(tenant, id);
        ETags.check("Identity provider", expectedVersion, p.getRowVersion());
        validateIssuer(r.issuerUri());
        p.update(r.issuerUri(), r.realmName(), r.providerType(), r.expectedAudience(), r.tenantClaimName(), r.enabled());
        providers.saveAndFlush(p);
        publishProvider(tenant, p, "TenantIdentityProviderUpdated");
        return toResponse(p);
    }

    // ------------------------------------------------------------------ principals

    @PreAuthorize(Roles.CAN_READ)
    public List<PrincipalResponse> listPrincipals(String tenantPublicId) {
        Tenant tenant = scope.require(tenantPublicId);
        Map<Long, Organization> orgs = organizationsById(tenant);
        return principals.findByTenantIdOrderByDisplayName(tenant.getId()).stream().map(p -> toResponse(tenant, p, orgs)).toList();
    }

    @PreAuthorize(Roles.CAN_READ)
    public PrincipalResponse getPrincipal(String tenantPublicId, long principalId) {
        Tenant tenant = scope.require(tenantPublicId);
        return toResponse(tenant, findPrincipal(tenant, principalId), organizationsById(tenant));
    }

    @PreAuthorize(Roles.CAN_MANAGE_TENANT_DATA)
    @Transactional
    public PrincipalResponse createPrincipal(String tenantPublicId, CreatePrincipalRequest r) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        boolean trusted = providers.findByTenantIdOrderById(tenant.getId()).stream()
                .anyMatch(p -> p.isEnabled() && p.getIssuerUri().equals(r.issuerUri()));
        if (!trusted) {
            throw new ApiException.BusinessRule("ISSUER_NOT_TRUSTED",
                    "Issuer " + r.issuerUri() + " is not an enabled identity provider of this tenant");
        }
        if (principals.existsByTenantIdAndIssuerUriAndSubjectId(tenant.getId(), r.issuerUri(), r.subjectId())) {
            throw new ApiException.Conflict("PRINCIPAL_EXISTS", "This issuer/subject is already registered in the tenant");
        }
        TenantPrincipal p = principals.saveAndFlush(new TenantPrincipal(tenant.getId(), r.issuerUri(), r.subjectId(),
                r.principalType(), r.displayName()));
        publishPrincipal(tenant, p, "TenantPrincipalRegistered");
        return toResponse(tenant, p, organizationsById(tenant));
    }

    @PreAuthorize(Roles.CAN_MANAGE_TENANT_DATA)
    @Transactional
    public PrincipalResponse updatePrincipal(String tenantPublicId, long principalId, UpdatePrincipalRequest r) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        TenantPrincipal p = findPrincipal(tenant, principalId);
        p.update(r.displayName(), r.principalType(), r.enabled());
        principals.saveAndFlush(p);
        publishPrincipal(tenant, p, "TenantPrincipalUpdated");
        return toResponse(tenant, p, organizationsById(tenant));
    }

    @PreAuthorize(Roles.CAN_MANAGE_TENANT_DATA)
    @Transactional
    public PrincipalResponse grantOrganizationAccess(String tenantPublicId, long principalId, String organizationPublicId,
                                                     OrganizationAccessRequest r) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        TenantPrincipal p = findPrincipal(tenant, principalId);
        Organization org = findOrganization(tenant, organizationPublicId);
        Instant now = clock.instant();
        Instant expiresAt = r == null ? null : r.expiresAt();
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw new ApiException.BusinessRule("INVALID_EXPIRY", "expiresAt must be in the future");
        }
        if (org.getStatus() != Organization.Status.ACTIVE) {
            throw new ApiException.BusinessRule("ORGANIZATION_INACTIVE", "Access can only be granted to an ACTIVE organization");
        }
        String grantedBy = currentActor.get().auditName();
        PrincipalOrganizationAccess.Key key = new PrincipalOrganizationAccess.Key(tenant.getId(), p.getId(), org.getId());
        access.findById(key).ifPresentOrElse(a -> a.regrant(grantedBy, now, expiresAt),
                () -> access.save(new PrincipalOrganizationAccess(tenant.getId(), p.getId(), org.getId(), grantedBy, now, expiresAt)));
        access.flush();
        publishAccess(tenant, p, org, "PrincipalOrganizationAccessGranted", expiresAt);
        return toResponse(tenant, p, organizationsById(tenant));
    }

    @PreAuthorize(Roles.CAN_MANAGE_TENANT_DATA)
    @Transactional
    public void revokeOrganizationAccess(String tenantPublicId, long principalId, String organizationPublicId) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        TenantPrincipal p = findPrincipal(tenant, principalId);
        Organization org = findOrganization(tenant, organizationPublicId);
        PrincipalOrganizationAccess.Key key = new PrincipalOrganizationAccess.Key(tenant.getId(), p.getId(), org.getId());
        if (!access.existsById(key)) {
            throw new ApiException.NotFound("Organization access", principalId + "/" + organizationPublicId);
        }
        access.deleteById(key);
        publishAccess(tenant, p, org, "PrincipalOrganizationAccessRevoked", null);
    }

    // ------------------------------------------------------------------ helpers

    /** Issuers must be absolute https URLs; plain http is accepted only for localhost (local Keycloak). */
    static void validateIssuer(String issuer) {
        try {
            URI uri = new URI(issuer);
            boolean local = "localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
            boolean ok = uri.isAbsolute() && uri.getHost() != null && uri.getQuery() == null && uri.getFragment() == null
                    && ("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme()) && local));
            if (!ok) {
                throw new URISyntaxException(issuer, "not an https issuer");
            }
        } catch (URISyntaxException e) {
            throw new ApiException.BadRequest("INVALID_ISSUER",
                    "issuerUri must be an absolute https URL without query or fragment (http allowed only for localhost)");
        }
    }

    private TenantIdentityProvider findProvider(Tenant tenant, long id) {
        return providers.findByTenantIdAndId(tenant.getId(), id).orElseThrow(() -> new ApiException.NotFound("Identity provider", id));
    }

    private TenantPrincipal findPrincipal(Tenant tenant, long id) {
        return principals.findByTenantIdAndId(tenant.getId(), id).orElseThrow(() -> new ApiException.NotFound("Principal", id));
    }

    private Organization findOrganization(Tenant tenant, String publicId) {
        return organizations.findByTenantIdAndPublicId(tenant.getId(), publicId)
                .orElseThrow(() -> new ApiException.NotFound("Organization", publicId));
    }

    private Map<Long, Organization> organizationsById(Tenant tenant) {
        Map<Long, Organization> map = new HashMap<>();
        organizations.findByTenantIdOrderByOrganizationCode(tenant.getId()).forEach(o -> map.put(o.getId(), o));
        return map;
    }

    private static IdentityProviderResponse toResponse(TenantIdentityProvider p) {
        return new IdentityProviderResponse(p.getId(), p.getIssuerUri(), p.getRealmName(), p.getProviderType(),
                p.getExpectedAudience(), p.getTenantClaimName(), p.isEnabled(), p.getCreatedAt(), p.getRowVersion());
    }

    private PrincipalResponse toResponse(Tenant tenant, TenantPrincipal p, Map<Long, Organization> orgs) {
        Instant now = clock.instant();
        List<OrganizationAccessResponse> grants = access.findByTenantIdAndPrincipalId(tenant.getId(), p.getId()).stream()
                .map(a -> {
                    Organization o = orgs.get(a.getOrganizationId());
                    return new OrganizationAccessResponse(o == null ? null : o.getPublicId(), o == null ? null : o.getOrganizationCode(),
                            a.getGrantedBy(), a.getGrantedAt(), a.getExpiresAt(),
                            a.getExpiresAt() == null || a.getExpiresAt().isAfter(now));
                }).toList();
        return new PrincipalResponse(p.getId(), p.getIssuerUri(), p.getSubjectId(), p.getPrincipalType(), p.getDisplayName(),
                p.isEnabled(), p.getCreatedAt(), grants);
    }

    private void publishProvider(Tenant tenant, TenantIdentityProvider p, String eventType) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenant.getPublicId());
        payload.put("identityProviderId", p.getId());
        payload.put("issuerUri", p.getIssuerUri());
        payload.put("expectedAudience", p.getExpectedAudience());
        payload.put("tenantClaimName", p.getTenantClaimName());
        payload.put("enabled", p.isEnabled());
        outbox.append(tenant.getPublicId(), "TenantIdentityProvider", String.valueOf(p.getId()), p.getRowVersion(), eventType, payload);
    }

    private void publishPrincipal(Tenant tenant, TenantPrincipal p, String eventType) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenant.getPublicId());
        payload.put("principalId", p.getId());
        payload.put("issuerUri", p.getIssuerUri());
        payload.put("subjectId", p.getSubjectId());
        payload.put("principalType", p.getPrincipalType().name());
        payload.put("enabled", p.isEnabled());
        outbox.append(tenant.getPublicId(), "TenantPrincipal", String.valueOf(p.getId()), 0, eventType, payload);
    }

    private void publishAccess(Tenant tenant, TenantPrincipal p, Organization org, String eventType, Instant expiresAt) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenant.getPublicId());
        payload.put("principalId", p.getId());
        payload.put("subjectId", p.getSubjectId());
        payload.put("organizationId", org.getPublicId());
        payload.put("expiresAt", expiresAt == null ? null : expiresAt.toString());
        outbox.append(tenant.getPublicId(), "TenantPrincipal", String.valueOf(p.getId()), 0, eventType, payload);
    }
}
