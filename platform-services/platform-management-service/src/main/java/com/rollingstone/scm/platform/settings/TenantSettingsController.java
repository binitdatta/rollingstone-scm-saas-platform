package com.rollingstone.scm.platform.settings;

import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.platform.common.web.ETags;
import com.rollingstone.scm.platform.settings.TenantSettingsService.ConfigurationRequest;
import com.rollingstone.scm.platform.settings.TenantSettingsService.ConfigurationResponse;
import com.rollingstone.scm.platform.settings.TenantSettingsService.FeatureFlagRequest;
import com.rollingstone.scm.platform.settings.TenantSettingsService.FeatureFlagResponse;

import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1/tenants/{tenantId}")
@Tag(name = "Tenant settings", description = "Configuration (SaaS-004) and feature flags (SaaS-005)")
public class TenantSettingsController {

    private final TenantSettingsService settings;

    public TenantSettingsController(TenantSettingsService settings) {
        this.settings = settings;
    }

    @GetMapping("/configurations")
    public List<ConfigurationResponse> configurations(@PathVariable String tenantId) {
        return settings.listConfigurations(tenantId);
    }

    @GetMapping("/configurations/{key}")
    public ResponseEntity<ConfigurationResponse> configuration(@PathVariable String tenantId, @PathVariable String key) {
        ConfigurationResponse c = settings.getConfiguration(tenantId, key);
        return ETags.ok(c, c.version());
    }

    @PutMapping("/configurations/{key}")
    public ResponseEntity<ConfigurationResponse> putConfiguration(@PathVariable String tenantId, @PathVariable String key,
                                                                  @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                                  @Valid @RequestBody ConfigurationRequest request) {
        var result = settings.putConfiguration(tenantId, key, request, ETags.optionalVersion(ifMatch));
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .header(HttpHeaders.ETAG, ETags.of(result.body().version())).body(result.body());
    }

    @GetMapping("/feature-flags")
    public List<FeatureFlagResponse> featureFlags(@PathVariable String tenantId) {
        return settings.listFeatureFlags(tenantId);
    }

    @GetMapping("/feature-flags/{featureCode}")
    public ResponseEntity<FeatureFlagResponse> featureFlag(@PathVariable String tenantId, @PathVariable String featureCode) {
        FeatureFlagResponse f = settings.getFeatureFlag(tenantId, featureCode);
        return ETags.ok(f, f.version());
    }

    @PutMapping("/feature-flags/{featureCode}")
    public ResponseEntity<FeatureFlagResponse> putFeatureFlag(@PathVariable String tenantId, @PathVariable String featureCode,
                                                              @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                              @Valid @RequestBody FeatureFlagRequest request) {
        var result = settings.putFeatureFlag(tenantId, featureCode, request, ETags.optionalVersion(ifMatch));
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .header(HttpHeaders.ETAG, ETags.of(result.body().version())).body(result.body());
    }
}
