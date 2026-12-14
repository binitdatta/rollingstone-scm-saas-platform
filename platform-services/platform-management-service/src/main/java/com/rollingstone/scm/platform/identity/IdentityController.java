package com.rollingstone.scm.platform.identity;

import java.net.URI;
import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.platform.common.web.ETags;
import com.rollingstone.scm.platform.identity.IdentityService.CreatePrincipalRequest;
import com.rollingstone.scm.platform.identity.IdentityService.IdentityProviderRequest;
import com.rollingstone.scm.platform.identity.IdentityService.IdentityProviderResponse;
import com.rollingstone.scm.platform.identity.IdentityService.OrganizationAccessRequest;
import com.rollingstone.scm.platform.identity.IdentityService.PrincipalResponse;
import com.rollingstone.scm.platform.identity.IdentityService.UpdatePrincipalRequest;

import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1/tenants/{tenantId}")
@Tag(name = "Identity", description = "Trusted identity providers, principals and organization access")
public class IdentityController {

    private final IdentityService identity;

    public IdentityController(IdentityService identity) {
        this.identity = identity;
    }

    @GetMapping("/identity-providers")
    public List<IdentityProviderResponse> providers(@PathVariable String tenantId) {
        return identity.listProviders(tenantId);
    }

    @GetMapping("/identity-providers/{providerId}")
    public ResponseEntity<IdentityProviderResponse> provider(@PathVariable String tenantId, @PathVariable long providerId) {
        IdentityProviderResponse p = identity.getProvider(tenantId, providerId);
        return ETags.ok(p, p.version());
    }

    @PostMapping("/identity-providers")
    public ResponseEntity<IdentityProviderResponse> createProvider(@PathVariable String tenantId,
                                                                   @Valid @RequestBody IdentityProviderRequest request) {
        IdentityProviderResponse p = identity.createProvider(tenantId, request);
        return ResponseEntity.created(URI.create("/api/v1/tenants/" + tenantId + "/identity-providers/" + p.identityProviderId()))
                .header(HttpHeaders.ETAG, ETags.of(p.version())).body(p);
    }

    @PutMapping("/identity-providers/{providerId}")
    public ResponseEntity<IdentityProviderResponse> updateProvider(@PathVariable String tenantId, @PathVariable long providerId,
                                                                   @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                                   @Valid @RequestBody IdentityProviderRequest request) {
        long expected = ETags.requireVersion(ifMatch);
        IdentityProviderResponse p = identity.updateProvider(tenantId, providerId, request, expected);
        return ETags.ok(p, p.version());
    }

    @GetMapping("/principals")
    public List<PrincipalResponse> principals(@PathVariable String tenantId) {
        return identity.listPrincipals(tenantId);
    }

    @GetMapping("/principals/{principalId}")
    public PrincipalResponse principal(@PathVariable String tenantId, @PathVariable long principalId) {
        return identity.getPrincipal(tenantId, principalId);
    }

    @PostMapping("/principals")
    public ResponseEntity<PrincipalResponse> createPrincipal(@PathVariable String tenantId,
                                                             @Valid @RequestBody CreatePrincipalRequest request) {
        PrincipalResponse p = identity.createPrincipal(tenantId, request);
        return ResponseEntity.created(URI.create("/api/v1/tenants/" + tenantId + "/principals/" + p.principalId())).body(p);
    }

    @PutMapping("/principals/{principalId}")
    public PrincipalResponse updatePrincipal(@PathVariable String tenantId, @PathVariable long principalId,
                                             @Valid @RequestBody UpdatePrincipalRequest request) {
        return identity.updatePrincipal(tenantId, principalId, request);
    }

    @PutMapping("/principals/{principalId}/organization-access/{organizationId}")
    public PrincipalResponse grant(@PathVariable String tenantId, @PathVariable long principalId,
                                   @PathVariable String organizationId,
                                   @RequestBody(required = false) OrganizationAccessRequest request) {
        return identity.grantOrganizationAccess(tenantId, principalId, organizationId, request);
    }

    @DeleteMapping("/principals/{principalId}/organization-access/{organizationId}")
    public ResponseEntity<Void> revoke(@PathVariable String tenantId, @PathVariable long principalId,
                                       @PathVariable String organizationId) {
        identity.revokeOrganizationAccess(tenantId, principalId, organizationId);
        return ResponseEntity.noContent().build();
    }
}
