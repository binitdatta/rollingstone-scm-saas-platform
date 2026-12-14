package com.rollingstone.scm.platform.subscription;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.platform.catalog.CatalogRepositories.PlatformModuleRepository;
import com.rollingstone.scm.platform.catalog.CatalogRepositories.SubscriptionPlanRepository;
import com.rollingstone.scm.platform.catalog.SubscriptionPlan;
import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.json.JsonSupport;
import com.rollingstone.scm.platform.common.security.Roles;
import com.rollingstone.scm.platform.common.web.ETags;
import com.rollingstone.scm.platform.outbox.OutboxWriter;
import com.rollingstone.scm.platform.subscription.SubscriptionDtos.EntitlementRequest;
import com.rollingstone.scm.platform.subscription.SubscriptionDtos.EntitlementResponse;
import com.rollingstone.scm.platform.subscription.SubscriptionDtos.SubscriptionRequest;
import com.rollingstone.scm.platform.subscription.SubscriptionDtos.SubscriptionResponse;
import com.rollingstone.scm.platform.subscription.SubscriptionRepositories.TenantEntitlementRepository;
import com.rollingstone.scm.platform.subscription.SubscriptionRepositories.TenantSubscriptionRepository;
import com.rollingstone.scm.platform.tenant.Tenant;
import com.rollingstone.scm.platform.tenant.TenantScope;

/**
 * Subscriptions (SaaS-006) and entitlements (SaaS-003). Commercial data: tenants may read their own, only
 * platform-admin may change it.
 */
@Service
@Transactional(readOnly = true)
public class SubscriptionService {

    private final TenantSubscriptionRepository subscriptions;
    private final TenantEntitlementRepository entitlements;
    private final SubscriptionPlanRepository plans;
    private final PlatformModuleRepository modules;
    private final TenantScope scope;
    private final JsonSupport json;
    private final OutboxWriter outbox;
    private final Clock clock;

    public SubscriptionService(TenantSubscriptionRepository subscriptions, TenantEntitlementRepository entitlements,
                               SubscriptionPlanRepository plans, PlatformModuleRepository modules, TenantScope scope,
                               JsonSupport json, OutboxWriter outbox, Clock clock) {
        this.subscriptions = subscriptions;
        this.entitlements = entitlements;
        this.plans = plans;
        this.modules = modules;
        this.scope = scope;
        this.json = json;
        this.outbox = outbox;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ subscriptions

    @PreAuthorize(Roles.CAN_READ)
    public List<SubscriptionResponse> listSubscriptions(String tenantPublicId) {
        Tenant tenant = scope.require(tenantPublicId);
        Instant now = clock.instant();
        return subscriptions.findByTenantIdOrderByStartsAtDesc(tenant.getId()).stream().map(s -> toResponse(s, now)).toList();
    }

    @PreAuthorize(Roles.CAN_READ)
    public SubscriptionResponse getSubscription(String tenantPublicId, long subscriptionId) {
        Tenant tenant = scope.require(tenantPublicId);
        return toResponse(findSubscription(tenant, subscriptionId), clock.instant());
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public SubscriptionResponse createSubscription(String tenantPublicId, SubscriptionRequest request) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        SubscriptionPlan plan = requireEnabledPlan(request.planCode());
        validatePeriod(request.startsAt(), request.endsAt());
        assertNoOverlap(tenant, null, request);
        TenantSubscription s = subscriptions.saveAndFlush(new TenantSubscription(tenant.getId(), plan.getId(), request.status(),
                request.startsAt(), request.endsAt(), request.externalContractRef()));
        publishSubscription(tenant, s, plan, "TenantSubscriptionCreated");
        return toResponse(s, clock.instant());
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public SubscriptionResponse updateSubscription(String tenantPublicId, long subscriptionId, SubscriptionRequest request,
                                                   long expectedVersion) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        TenantSubscription s = findSubscription(tenant, subscriptionId);
        ETags.check("Subscription", expectedVersion, s.getRowVersion());
        SubscriptionPlan plan = requireEnabledPlan(request.planCode());
        validatePeriod(request.startsAt(), request.endsAt());
        assertNoOverlap(tenant, s.getId(), request);
        s.update(plan.getId(), request.status(), request.startsAt(), request.endsAt(), request.externalContractRef());
        subscriptions.saveAndFlush(s);
        publishSubscription(tenant, s, plan, "TenantSubscriptionUpdated");
        return toResponse(s, clock.instant());
    }

    // ------------------------------------------------------------------ entitlements

    @PreAuthorize(Roles.CAN_READ)
    public List<EntitlementResponse> listEntitlements(String tenantPublicId) {
        Tenant tenant = scope.require(tenantPublicId);
        Instant now = clock.instant();
        return entitlements.findByTenantIdOrderByModuleCode(tenant.getId()).stream().map(e -> toResponse(e, now)).toList();
    }

    @PreAuthorize(Roles.CAN_READ)
    public EntitlementResponse getEntitlement(String tenantPublicId, String moduleCode) {
        Tenant tenant = scope.require(tenantPublicId);
        return toResponse(entitlements.findByTenantIdAndModuleCode(tenant.getId(), moduleCode)
                .orElseThrow(() -> new ApiException.NotFound("Entitlement", moduleCode)), clock.instant());
    }

    /** Upsert. Creating needs no version; changing an existing entitlement requires If-Match. */
    public record UpsertResult<T>(T body, boolean created) {
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public UpsertResult<EntitlementResponse> putEntitlement(String tenantPublicId, String moduleCode, EntitlementRequest request,
                                                            Long expectedVersion) {
        Tenant tenant = scope.requireWritable(tenantPublicId);
        if (!modules.existsById(moduleCode)) {
            throw new ApiException.BusinessRule("UNKNOWN_MODULE", "Module " + moduleCode + " does not exist in the catalog");
        }
        Instant validFrom = request.validFrom() != null ? request.validFrom() : clock.instant();
        validatePeriod(validFrom, request.validUntil());
        if (request.limits() != null && !request.limits().isNull() && !request.limits().isObject()) {
            throw new ApiException.BadRequest("INVALID_LIMITS", "limits must be a JSON object");
        }
        String limits = request.limits() == null || request.limits().isNull() ? null : json.write(request.limits());
        TenantEntitlement existing = entitlements.findByTenantIdAndModuleCode(tenant.getId(), moduleCode).orElse(null);
        boolean created = existing == null;
        TenantEntitlement e;
        if (created) {
            e = entitlements.saveAndFlush(new TenantEntitlement(tenant.getId(), moduleCode, request.enabled(), validFrom,
                    request.validUntil(), limits));
        } else {
            ETags.check("Entitlement", ETags.requireVersionValue(expectedVersion), existing.getRowVersion());
            existing.update(request.enabled(), validFrom, request.validUntil(), limits);
            e = entitlements.saveAndFlush(existing);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenant.getPublicId());
        payload.put("moduleCode", moduleCode);
        payload.put("enabled", e.isEnabled());
        payload.put("validFrom", e.getValidFrom().toString());
        payload.put("validUntil", e.getValidUntil() == null ? null : e.getValidUntil().toString());
        outbox.append(tenant.getPublicId(), "TenantEntitlement", tenant.getPublicId() + ":" + moduleCode, e.getRowVersion(),
                "TenantEntitlementChanged", payload);
        return new UpsertResult<>(toResponse(e, clock.instant()), created);
    }

    // ------------------------------------------------------------------ rules

    private TenantSubscription findSubscription(Tenant tenant, long id) {
        return subscriptions.findByTenantIdAndId(tenant.getId(), id)
                .orElseThrow(() -> new ApiException.NotFound("Subscription", id));
    }

    private SubscriptionPlan requireEnabledPlan(String planCode) {
        SubscriptionPlan plan = plans.findByPlanCode(planCode)
                .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_PLAN", "Plan " + planCode + " does not exist"));
        if (!plan.isEnabled()) {
            throw new ApiException.BusinessRule("PLAN_DISABLED", "Plan " + planCode + " is not available for sale");
        }
        return plan;
    }

    private static void validatePeriod(Instant from, Instant until) {
        if (until != null && !until.isAfter(from)) {
            throw new ApiException.BusinessRule("INVALID_PERIOD", "The end of the period must be after its start");
        }
    }

    /** A tenant has at most one TRIAL/ACTIVE subscription for any instant: overlapping periods are rejected. */
    private void assertNoOverlap(Tenant tenant, Long ignoreId, SubscriptionRequest request) {
        if (request.status() != TenantSubscription.Status.TRIAL && request.status() != TenantSubscription.Status.ACTIVE) {
            return;
        }
        Instant start = request.startsAt();
        Instant end = request.endsAt() == null ? Instant.MAX : request.endsAt();
        boolean overlap = subscriptions.findByTenantIdOrderByStartsAtDesc(tenant.getId()).stream()
                .filter(s -> !s.getId().equals(ignoreId))
                .filter(s -> s.getStatus() == TenantSubscription.Status.TRIAL || s.getStatus() == TenantSubscription.Status.ACTIVE)
                .anyMatch(s -> s.getStartsAt().isBefore(end) && (s.getEndsAt() == null || s.getEndsAt().isAfter(start)));
        if (overlap) {
            throw new ApiException.Conflict("SUBSCRIPTION_OVERLAP",
                    "Tenant " + tenant.getTenantCode() + " already has a TRIAL/ACTIVE subscription in that period");
        }
    }

    private SubscriptionResponse toResponse(TenantSubscription s, Instant now) {
        String planCode = plans.findById(s.getPlanId()).map(SubscriptionPlan::getPlanCode).orElse("?");
        return new SubscriptionResponse(s.getId(), planCode, s.getStatus(), s.getStartsAt(), s.getEndsAt(),
                s.getExternalContractRef(), s.isInForceAt(now), s.getRowVersion());
    }

    private EntitlementResponse toResponse(TenantEntitlement e, Instant now) {
        boolean effective = e.isEnabled() && !e.getValidFrom().isAfter(now) && (e.getValidUntil() == null || e.getValidUntil().isAfter(now));
        return new EntitlementResponse(e.getModuleCode(), e.isEnabled(), e.getValidFrom(), e.getValidUntil(),
                json.read(e.getLimitsJson()), effective, e.getRowVersion());
    }

    private void publishSubscription(Tenant tenant, TenantSubscription s, SubscriptionPlan plan, String eventType) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tenantId", tenant.getPublicId());
        payload.put("subscriptionId", s.getId());
        payload.put("planCode", plan.getPlanCode());
        payload.put("status", s.getStatus().name());
        payload.put("startsAt", s.getStartsAt().toString());
        payload.put("endsAt", s.getEndsAt() == null ? null : s.getEndsAt().toString());
        outbox.append(tenant.getPublicId(), "TenantSubscription", String.valueOf(s.getId()), s.getRowVersion(), eventType, payload);
    }
}
