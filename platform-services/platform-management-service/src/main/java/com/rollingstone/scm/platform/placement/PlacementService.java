package com.rollingstone.scm.platform.placement;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.security.Roles;
import com.rollingstone.scm.platform.outbox.OutboxWriter;
import com.rollingstone.scm.platform.tenant.Tenant;
import com.rollingstone.scm.platform.tenant.TenantScope;

/**
 * Where each tenant's data lives per service (SaaS-002). Infrastructure detail: visible to platform staff only.
 * Credentials are never stored - only a reference into the secret store.
 */
@Service
@Transactional(readOnly = true)
public class PlacementService {

    private static final Pattern SECRET_REF = Pattern.compile("^(vault|aws-sm|azure-kv|gcp-sm)://[A-Za-z0-9/_.-]{3,500}$");
    private static final Pattern DATABASE = Pattern.compile("^[a-z][a-z0-9_]{0,63}$");

    public record PlacementRequest(@NotBlank @Size(max = 255) String databaseHost, @NotBlank @Size(max = 64) String databaseName,
                                   @NotBlank @Size(max = 512) String credentialSecretRef, @Size(max = 64) String regionCode,
                                   @NotNull TenantDataPlacement.Status status) {
    }

    public record PlacementResponse(long placementId, String serviceCode, String databaseHost, String databaseName,
                                    String credentialSecretRef, String regionCode, TenantDataPlacement.Status status) {
        static PlacementResponse of(TenantDataPlacement p) {
            return new PlacementResponse(p.getId(), p.getServiceCode(), p.getDatabaseHost(), p.getDatabaseName(),
                    p.getCredentialSecretRef(), p.getRegionCode(), p.getStatus());
        }
    }

    private final TenantDataPlacement.Repository placements;
    private final TenantScope scope;
    private final OutboxWriter outbox;

    public PlacementService(TenantDataPlacement.Repository placements, TenantScope scope, OutboxWriter outbox) {
        this.placements = placements;
        this.scope = scope;
        this.outbox = outbox;
    }

    @PreAuthorize(Roles.IS_PLATFORM_STAFF)
    public List<PlacementResponse> list(String tenantPublicId) {
        Tenant tenant = scope.require(tenantPublicId);
        return placements.findByTenantIdOrderByServiceCode(tenant.getId()).stream().map(PlacementResponse::of).toList();
    }

    /** Re-points a service's data for a tenant (e.g. after a migration to a dedicated cluster). */
    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public PlacementResponse put(String tenantPublicId, String serviceCode, PlacementRequest r) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        if (!SECRET_REF.matcher(r.credentialSecretRef()).matches()) {
            throw new ApiException.BadRequest("INVALID_SECRET_REF",
                    "credentialSecretRef must reference a secret store (vault://, aws-sm://, azure-kv://, gcp-sm://), never a password");
        }
        if (!DATABASE.matcher(r.databaseName()).matches()) {
            throw new ApiException.BadRequest("INVALID_DATABASE_NAME", "databaseName must be lower-case letters, digits and '_'");
        }
        TenantDataPlacement p = placements.findByTenantIdAndServiceCode(tenant.getId(), serviceCode)
                .orElseThrow(() -> new ApiException.NotFound("Data placement", serviceCode));
        p.update(r.databaseHost(), r.databaseName(), r.credentialSecretRef(), r.regionCode(), r.status());
        placements.saveAndFlush(p);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenant.getPublicId());
        payload.put("serviceCode", serviceCode);
        payload.put("databaseHost", p.getDatabaseHost());
        payload.put("databaseName", p.getDatabaseName());
        payload.put("regionCode", p.getRegionCode());
        payload.put("status", p.getStatus().name());
        outbox.append(tenant.getPublicId(), "TenantDataPlacement", tenant.getPublicId() + ":" + serviceCode, 0,
                "TenantDataPlacementChanged", payload);
        return PlacementResponse.of(p);
    }
}
