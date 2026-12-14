package com.rollingstone.scm.platform.tenant;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Currency;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.security.CurrentActor;
import com.rollingstone.scm.platform.common.security.Roles;
import com.rollingstone.scm.platform.common.security.TenantAccessPolicy;
import com.rollingstone.scm.platform.common.web.ETags;
import com.rollingstone.scm.platform.outbox.OutboxWriter;
import com.rollingstone.scm.platform.tenant.TenantDtos.CreateTenantRequest;
import com.rollingstone.scm.platform.tenant.TenantDtos.UpdateTenantRequest;

/** Tenant registry (SaaS-001, SaaS-010). Authorization lives here so the REST API and the UI share it. */
@Service
@Transactional(readOnly = true)
public class TenantService {

    public static final String AGGREGATE = "Tenant";

    private final TenantRepository tenants;
    private final TenantScope scope;
    private final TenantAccessPolicy accessPolicy;
    private final CurrentActor currentActor;
    private final OutboxWriter outbox;

    public TenantService(TenantRepository tenants, TenantScope scope, TenantAccessPolicy accessPolicy,
                         CurrentActor currentActor, OutboxWriter outbox) {
        this.tenants = tenants;
        this.scope = scope;
        this.accessPolicy = accessPolicy;
        this.currentActor = currentActor;
        this.outbox = outbox;
    }

    @PreAuthorize(Roles.CAN_READ)
    public Page<Tenant> search(Tenant.Status status, String q, Pageable pageable) {
        String query = q == null || q.isBlank() ? null : q.trim();
        return tenants.search(accessPolicy.confinedTenantId(), status, query, pageable);
    }

    @PreAuthorize(Roles.CAN_READ)
    public Tenant get(String tenantPublicId) {
        return scope.require(tenantPublicId);
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public Tenant create(CreateTenantRequest request) {
        if (tenants.existsByTenantCode(request.tenantCode())) {
            throw new ApiException.Conflict("TENANT_CODE_EXISTS", "Tenant code " + request.tenantCode() + " is already used");
        }
        validateRegionalSettings(request.defaultCurrency(), request.timeZone());
        Tenant tenant = tenants.saveAndFlush(new Tenant(UUID.randomUUID().toString(), request.tenantCode(),
                request.tenantName(), request.isolationMode(), request.defaultLocale(), request.defaultCurrency(),
                request.timeZone(), currentActor.get().auditName()));
        outbox.append(tenant.getPublicId(), AGGREGATE, tenant.getPublicId(), tenant.getRowVersion(), "TenantCreated",
                snapshot(tenant));
        return tenant;
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public Tenant update(String tenantPublicId, UpdateTenantRequest request, long expectedVersion) {
        Tenant tenant = scope.require(tenantPublicId);
        ETags.check(AGGREGATE, expectedVersion, tenant.getRowVersion());
        validateRegionalSettings(request.defaultCurrency(), request.timeZone());
        tenant.updateProfile(request.tenantName(), request.isolationMode(), request.defaultLocale(),
                request.defaultCurrency(), request.timeZone(), currentActor.get().auditName());
        tenants.saveAndFlush(tenant);
        outbox.append(tenant.getPublicId(), AGGREGATE, tenant.getPublicId(), tenant.getRowVersion(), "TenantUpdated",
                snapshot(tenant));
        return tenant;
    }

    @PreAuthorize(Roles.CAN_READ)
    public Map<Tenant.Status, Long> countByStatus() {
        Map<Tenant.Status, Long> counts = new EnumMap<>(Tenant.Status.class);
        for (Tenant.Status s : Tenant.Status.values()) {
            counts.put(s, 0L);
        }
        String confined = accessPolicy.confinedTenantId();
        if (confined != null) {
            tenants.findByPublicId(confined).ifPresent(t -> counts.put(t.getStatus(), 1L));
            return counts;
        }
        for (Object[] row : tenants.countByStatus()) {
            counts.put((Tenant.Status) row[0], (Long) row[1]);
        }
        return counts;
    }

    static void validateRegionalSettings(String currency, String timeZone) {
        try {
            Currency.getInstance(currency);
        } catch (IllegalArgumentException e) {
            throw new ApiException.BusinessRule("INVALID_CURRENCY", currency + " is not an ISO-4217 currency");
        }
        try {
            ZoneId.of(timeZone);
        } catch (DateTimeException e) {
            throw new ApiException.BusinessRule("INVALID_TIME_ZONE", timeZone + " is not an IANA time zone such as America/Chicago");
        }
    }

    public static Map<String, Object> snapshot(Tenant t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tenantId", t.getPublicId());
        m.put("tenantCode", t.getTenantCode());
        m.put("tenantName", t.getTenantName());
        m.put("status", t.getStatus().name());
        m.put("isolationMode", t.getIsolationMode().name());
        m.put("defaultLocale", t.getDefaultLocale());
        m.put("defaultCurrency", t.getDefaultCurrency());
        m.put("timeZone", t.getTimeZone());
        return m;
    }
}
