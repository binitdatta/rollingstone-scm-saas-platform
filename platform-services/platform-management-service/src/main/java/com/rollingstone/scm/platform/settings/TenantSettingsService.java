package com.rollingstone.scm.platform.settings;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.json.JsonSupport;
import com.rollingstone.scm.platform.common.security.CurrentActor;
import com.rollingstone.scm.platform.common.security.Roles;
import com.rollingstone.scm.platform.common.web.ETags;
import com.rollingstone.scm.platform.outbox.OutboxWriter;
import com.rollingstone.scm.platform.settings.SettingsRepositories.TenantConfigurationRepository;
import com.rollingstone.scm.platform.settings.SettingsRepositories.TenantFeatureFlagRepository;
import com.rollingstone.scm.platform.subscription.SubscriptionService.UpsertResult;
import com.rollingstone.scm.platform.tenant.Tenant;
import com.rollingstone.scm.platform.tenant.TenantScope;

import tools.jackson.databind.JsonNode;

/**
 * Tenant configuration (SaaS-004) and feature flags (SaaS-005). Tenant admins manage their own; changes are
 * versioned (If-Match) and published so downstream services refresh their caches.
 */
@Service
@Transactional(readOnly = true)
public class TenantSettingsService {

    /** Dotted lower-case keys, e.g. {@code inventory.rotation-policy}. */
    private static final Pattern KEY = Pattern.compile("^[a-z][a-z0-9-]*(\\.[a-z0-9][a-z0-9-]*){0,7}$");
    private static final Pattern FLAG = Pattern.compile("^[a-z][a-z0-9]*(-[a-z0-9]+)*(\\.[a-z0-9]+(-[a-z0-9]+)*){0,5}$");

    public record ConfigurationRequest(@NotNull JsonNode value, @Size(max = 500) String description) {
    }

    public record ConfigurationResponse(String key, JsonNode value, String description, String updatedBy, Instant updatedAt,
                                        long version) {
    }

    public record FeatureFlagRequest(@NotNull Boolean enabled, JsonNode configuration) {
    }

    public record FeatureFlagResponse(String featureCode, boolean enabled, JsonNode configuration, long version) {
    }

    private final TenantConfigurationRepository configurations;
    private final TenantFeatureFlagRepository flags;
    private final TenantScope scope;
    private final CurrentActor currentActor;
    private final JsonSupport json;
    private final OutboxWriter outbox;

    public TenantSettingsService(TenantConfigurationRepository configurations, TenantFeatureFlagRepository flags,
                                 TenantScope scope, CurrentActor currentActor, JsonSupport json, OutboxWriter outbox) {
        this.configurations = configurations;
        this.flags = flags;
        this.scope = scope;
        this.currentActor = currentActor;
        this.json = json;
        this.outbox = outbox;
    }

    // ------------------------------------------------------------------ configuration

    @PreAuthorize(Roles.CAN_READ)
    public List<ConfigurationResponse> listConfigurations(String tenantPublicId) {
        Tenant tenant = scope.require(tenantPublicId);
        return configurations.findByTenantIdOrderByConfigurationKey(tenant.getId()).stream().map(this::toResponse).toList();
    }

    @PreAuthorize(Roles.CAN_READ)
    public ConfigurationResponse getConfiguration(String tenantPublicId, String key) {
        Tenant tenant = scope.require(tenantPublicId);
        return toResponse(configurations.findByTenantIdAndConfigurationKey(tenant.getId(), key)
                .orElseThrow(() -> new ApiException.NotFound("Configuration", key)));
    }

    @PreAuthorize(Roles.CAN_MANAGE_TENANT_DATA)
    @Transactional
    public UpsertResult<ConfigurationResponse> putConfiguration(String tenantPublicId, String key, ConfigurationRequest request,
                                                                Long expectedVersion) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        if (key.length() > 128 || !KEY.matcher(key).matches()) {
            throw new ApiException.BadRequest("INVALID_CONFIGURATION_KEY",
                    "Configuration keys are dotted lower-case names such as inventory.rotation-policy (max 128)");
        }
        if (request.value().isNull()) {
            throw new ApiException.BadRequest("INVALID_CONFIGURATION_VALUE", "value must not be null");
        }
        String actor = currentActor.get().auditName();
        String value = json.write(request.value());
        TenantConfiguration existing = configurations.findByTenantIdAndConfigurationKey(tenant.getId(), key).orElse(null);
        TenantConfiguration saved;
        if (existing == null) {
            saved = configurations.saveAndFlush(new TenantConfiguration(tenant.getId(), key, value, request.description(), actor));
        } else {
            ETags.check("Configuration", ETags.requireVersionValue(expectedVersion), existing.getRowVersion());
            existing.update(value, request.description(), actor);
            saved = configurations.saveAndFlush(existing);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenant.getPublicId());
        payload.put("key", key);
        payload.put("value", request.value());
        outbox.append(tenant.getPublicId(), "TenantConfiguration", tenant.getPublicId() + ":" + key, saved.getRowVersion(),
                "TenantConfigurationChanged", payload);
        return new UpsertResult<>(toResponse(saved), existing == null);
    }

    // ------------------------------------------------------------------ feature flags

    @PreAuthorize(Roles.CAN_READ)
    public List<FeatureFlagResponse> listFeatureFlags(String tenantPublicId) {
        Tenant tenant = scope.require(tenantPublicId);
        return flags.findByTenantIdOrderByFeatureCode(tenant.getId()).stream().map(this::toResponse).toList();
    }

    @PreAuthorize(Roles.CAN_READ)
    public FeatureFlagResponse getFeatureFlag(String tenantPublicId, String featureCode) {
        Tenant tenant = scope.require(tenantPublicId);
        return toResponse(flags.findByTenantIdAndFeatureCode(tenant.getId(), featureCode)
                .orElseThrow(() -> new ApiException.NotFound("Feature flag", featureCode)));
    }

    @PreAuthorize(Roles.CAN_MANAGE_TENANT_DATA)
    @Transactional
    public UpsertResult<FeatureFlagResponse> putFeatureFlag(String tenantPublicId, String featureCode, FeatureFlagRequest request,
                                                            Long expectedVersion) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        if (featureCode.length() > 128 || !FLAG.matcher(featureCode).matches()) {
            throw new ApiException.BadRequest("INVALID_FEATURE_CODE",
                    "Feature codes are lower-case kebab names such as wms.wave-planning-v2 (max 128)");
        }
        JsonNode cfg = request.configuration();
        if (cfg != null && !cfg.isNull() && !cfg.isObject()) {
            throw new ApiException.BadRequest("INVALID_FLAG_CONFIGURATION", "configuration must be a JSON object");
        }
        String configuration = cfg == null || cfg.isNull() ? null : json.write(cfg);
        TenantFeatureFlag existing = flags.findByTenantIdAndFeatureCode(tenant.getId(), featureCode).orElse(null);
        TenantFeatureFlag saved;
        if (existing == null) {
            saved = flags.saveAndFlush(new TenantFeatureFlag(tenant.getId(), featureCode, request.enabled(), configuration));
        } else {
            ETags.check("Feature flag", ETags.requireVersionValue(expectedVersion), existing.getRowVersion());
            existing.update(request.enabled(), configuration);
            saved = flags.saveAndFlush(existing);
        }
        outbox.append(tenant.getPublicId(), "TenantFeatureFlag", tenant.getPublicId() + ":" + featureCode, saved.getRowVersion(),
                "TenantFeatureFlagChanged", Map.of("tenantId", tenant.getPublicId(), "featureCode", featureCode,
                        "enabled", saved.isEnabled()));
        return new UpsertResult<>(toResponse(saved), existing == null);
    }

    private ConfigurationResponse toResponse(TenantConfiguration c) {
        return new ConfigurationResponse(c.getConfigurationKey(), json.read(c.getConfigurationValue()), c.getDescription(),
                c.getUpdatedBy(), c.getUpdatedAt(), c.getRowVersion());
    }

    private FeatureFlagResponse toResponse(TenantFeatureFlag f) {
        return new FeatureFlagResponse(f.getFeatureCode(), f.isEnabled(), json.read(f.getConfiguration()), f.getRowVersion());
    }
}
