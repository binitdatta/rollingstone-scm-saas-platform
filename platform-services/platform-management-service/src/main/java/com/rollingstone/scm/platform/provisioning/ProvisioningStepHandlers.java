package com.rollingstone.scm.platform.provisioning;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.platform.catalog.CatalogRepositories.PlanModuleRepository;
import com.rollingstone.scm.platform.catalog.PlanModule;
import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.json.JsonSupport;
import com.rollingstone.scm.platform.common.security.Actor;
import com.rollingstone.scm.platform.config.ScmPlatformProperties;
import com.rollingstone.scm.platform.outbox.OutboxWriter;
import com.rollingstone.scm.platform.placement.TenantDataPlacement;
import com.rollingstone.scm.platform.settings.SettingsRepositories.TenantConfigurationRepository;
import com.rollingstone.scm.platform.settings.TenantConfiguration;
import com.rollingstone.scm.platform.subscription.SubscriptionRepositories.TenantEntitlementRepository;
import com.rollingstone.scm.platform.subscription.SubscriptionRepositories.TenantSubscriptionRepository;
import com.rollingstone.scm.platform.subscription.TenantEntitlement;
import com.rollingstone.scm.platform.subscription.TenantSubscription;
import com.rollingstone.scm.platform.tenant.Tenant;
import com.rollingstone.scm.platform.tenant.TenantRepository;
import com.rollingstone.scm.platform.tenant.TenantService;

/**
 * The work behind every provisioning step. Each handler is IDEMPOTENT - running it twice leaves the same result as
 * running it once - because a crash between "did the work" and "recorded the step as done" makes the worker run the
 * step again. Each handler runs inside the transaction that marks its step SUCCEEDED.
 *
 * <p>Handlers throw {@link ApiException.BusinessRule} for permanent failures (no retry helps, e.g. no subscription)
 * and any other exception for transient ones (retried up to {@code scm.provisioning.max-step-attempts}).</p>
 */
@Component
public class ProvisioningStepHandlers {

    private final TenantRepository tenants;
    private final TenantSubscriptionRepository subscriptions;
    private final TenantEntitlementRepository entitlements;
    private final PlanModuleRepository planModules;
    private final TenantConfigurationRepository configurations;
    private final TenantDataPlacement.Repository placements;
    private final OutboxWriter outbox;
    private final JsonSupport json;
    private final ScmPlatformProperties properties;
    private final Clock clock;

    public ProvisioningStepHandlers(TenantRepository tenants, TenantSubscriptionRepository subscriptions,
                                    TenantEntitlementRepository entitlements, PlanModuleRepository planModules,
                                    TenantConfigurationRepository configurations, TenantDataPlacement.Repository placements,
                                    OutboxWriter outbox, JsonSupport json, ScmPlatformProperties properties, Clock clock) {
        this.tenants = tenants;
        this.subscriptions = subscriptions;
        this.entitlements = entitlements;
        this.planModules = planModules;
        this.configurations = configurations;
        this.placements = placements;
        this.outbox = outbox;
        this.json = json;
        this.properties = properties;
        this.clock = clock;
    }

    public void execute(String stepCode, ProvisioningJob job) {
        Tenant tenant = tenants.findById(job.getTenantId()).orElseThrow();
        switch (stepCode) {
            case "VALIDATE_TENANT", "VALIDATE_SUBSCRIPTION" -> requireSubscriptionInForce(tenant);
            case "APPLY_PLAN_ENTITLEMENTS" -> applyPlanEntitlements(tenant);
            case "SEED_DEFAULT_CONFIGURATION" -> seedDefaultConfiguration(tenant);
            case "REGISTER_DATA_PLACEMENTS" -> registerDataPlacements(tenant);
            case "ACTIVATE_TENANT" -> transition(tenant, Tenant.Status.ACTIVE, "TenantActivated");
            case "SUSPEND_TENANT" -> transition(tenant, Tenant.Status.SUSPENDED, "TenantSuspended");
            case "RESUME_TENANT" -> transition(tenant, Tenant.Status.ACTIVE, "TenantResumed");
            case "DISABLE_ENTITLEMENTS" -> entitlements.findByTenantIdOrderByModuleCode(tenant.getId()).forEach(TenantEntitlement::disable);
            case "RETIRE_DATA_PLACEMENTS" -> placements.findByTenantIdOrderByServiceCode(tenant.getId()).forEach(TenantDataPlacement::retire);
            case "DECOMMISSION_TENANT" -> transition(tenant, Tenant.Status.DECOMMISSIONED, "TenantDecommissioned");
            default -> throw new IllegalStateException("Unknown provisioning step " + stepCode);
        }
    }

    TenantSubscription requireSubscriptionInForce(Tenant tenant) {
        Instant now = clock.instant();
        return subscriptions.findByTenantIdOrderByStartsAtDesc(tenant.getId()).stream()
                .filter(s -> s.isInForceAt(now)).findFirst()
                .orElseThrow(() -> new ApiException.BusinessRule("NO_SUBSCRIPTION_IN_FORCE",
                        "Tenant " + tenant.getTenantCode() + " has no TRIAL or ACTIVE subscription in force; add one and retry"));
    }

    /** Plan modules become entitlements. Existing entitlements keep tenant-specific limits (manual overrides win). */
    private void applyPlanEntitlements(Tenant tenant) {
        TenantSubscription subscription = requireSubscriptionInForce(tenant);
        Instant now = clock.instant();
        for (PlanModule pm : planModules.findByPlanIdOrderByModuleCode(subscription.getPlanId())) {
            TenantEntitlement existing = entitlements.findByTenantIdAndModuleCode(tenant.getId(), pm.getModuleCode()).orElse(null);
            if (existing == null) {
                entitlements.save(new TenantEntitlement(tenant.getId(), pm.getModuleCode(), true, now,
                        subscription.getEndsAt(), pm.getLimitsJson()));
            } else if (!existing.isEnabled()) {
                existing.update(true, existing.getValidFrom(), subscription.getEndsAt(),
                        existing.getLimitsJson() != null ? existing.getLimitsJson() : pm.getLimitsJson());
            }
        }
    }

    private void seedDefaultConfiguration(Tenant tenant) {
        Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("localization.locale", tenant.getDefaultLocale());
        defaults.put("localization.currency", tenant.getDefaultCurrency());
        defaults.put("localization.time-zone", tenant.getTimeZone());
        defaults.put("security.session-idle-timeout-minutes", 30);
        defaults.put("inventory.rotation-policy", "FIFO");
        defaults.put("audit.retention-days", 365);
        defaults.forEach((key, value) -> {
            if (configurations.findByTenantIdAndConfigurationKey(tenant.getId(), key).isEmpty()) {
                configurations.save(new TenantConfiguration(tenant.getId(), key, json.write(value),
                        "Seeded by tenant provisioning", Actor.SYSTEM.auditName()));
            }
        });
    }

    /**
     * One placement per entitled module. SHARED tenants share a schema per service (row-level tenant_id isolation);
     * dedicated tenants get their own schema. Only a vault reference to the credentials is recorded.
     */
    private void registerDataPlacements(Tenant tenant) {
        String env = properties.environment();
        var cfg = properties.provisioning();
        for (TenantEntitlement e : entitlements.findByTenantIdOrderByModuleCode(tenant.getId())) {
            if (!e.isEnabled() || placements.findByTenantIdAndServiceCode(tenant.getId(), e.getModuleCode()).isPresent()) {
                continue;
            }
            String module = e.getModuleCode().toLowerCase();
            boolean shared = tenant.getIsolationMode() == Tenant.IsolationMode.SHARED;
            String database = shared ? "scm_" + module + "_db" : "scm_" + module + "_" + tenant.getTenantCode().toLowerCase().replace('-', '_');
            String secretRef = "vault://scm/" + env + "/" + module + "/" + (shared ? "shared" : tenant.getTenantCode().toLowerCase());
            placements.save(new TenantDataPlacement(tenant.getId(), e.getModuleCode(), cfg.defaultDatabaseHost(),
                    database.length() > 64 ? database.substring(0, 64) : database, secretRef, cfg.defaultRegion(),
                    TenantDataPlacement.Status.ACTIVE));
        }
    }

    private void transition(Tenant tenant, Tenant.Status target, String eventType) {
        if (tenant.getStatus() == target) {
            return; // already done by a previous attempt
        }
        tenant.transitionTo(target, Actor.SYSTEM.auditName());
        tenants.saveAndFlush(tenant);
        outbox.append(tenant.getPublicId(), TenantService.AGGREGATE, tenant.getPublicId(), tenant.getRowVersion(),
                eventType, TenantService.snapshot(tenant));
    }
}
