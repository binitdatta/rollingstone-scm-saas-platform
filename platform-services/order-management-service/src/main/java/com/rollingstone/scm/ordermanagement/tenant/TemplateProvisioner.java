package com.rollingstone.scm.ordermanagement.tenant;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.ordermanagement.change.ChangeRecorder;
import com.rollingstone.scm.ordermanagement.common.error.ApiException;

/**
 * Copies the platform template (every ACTIVE sales channel and return policy of the PLATFORM pseudo-tenant) into a tenant, in one
 * transaction, so a new tenant can take orders at once. Orders and everything on them are never in the
 * template: every tenant has its own.
 *
 * <p>Idempotent and additive: a row is copied only when the tenant has nothing with the same code, whatever its status.
 * Re-applying therefore adds what the template gained since, and never overwrites, re-activates or duplicates anything
 * the tenant changed, deactivated or archived.</p>
 *
 * <p>Plain SQL (INSERT ... SELECT) on purpose: a few rows per tenant in one statement, no entity loading.</p>
 */
@Service
public class TemplateProvisioner {

    static final String BY = "system:template-provisioning";
    private static final Logger log = LoggerFactory.getLogger(TemplateProvisioner.class);

    /** Copy statements in dependency order; :t = target tenant, :p = PLATFORM, :by = audit name. */
    static final Map<String, String> STATEMENTS = new LinkedHashMap<>();

    static {
        // channels only: a default ship-from facility belongs to the tenant (facility codes are tenant data)
        STATEMENTS.put("sales_channel", """
                INSERT INTO `sales_channel` (tenant_id, channel_code, channel_name, channel_type, default_facility_ref, status,
                       lifecycle_status, created_by, updated_by)
                SELECT :t, s.channel_code, s.channel_name, s.channel_type, NULL, 'OPEN', 'ACTIVE', :by, :by FROM `sales_channel` s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM `sales_channel` x WHERE x.tenant_id = :t AND x.channel_code = s.channel_code)""");
        // a tenant that already has an active policy for the same channel under another code keeps its own
        STATEMENTS.put("return_policy", """
                INSERT INTO scm_returns_db.return_policy (tenant_id, policy_code, policy_name, channel, return_days, auto_approve_limit,
                       limit_currency, restocking_fee_pct, lifecycle_status, created_by, updated_by)
                SELECT :t, s.policy_code, s.policy_name, s.channel, s.return_days, s.auto_approve_limit, s.limit_currency,
                       s.restocking_fee_pct, 'ACTIVE', :by, :by FROM scm_returns_db.return_policy s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM scm_returns_db.return_policy x WHERE x.tenant_id = :t
                        AND (x.policy_code = s.policy_code OR x.lifecycle_status = 'ACTIVE' AND x.channel <=> s.channel))""");
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final TenantRegistry.Repository registry;
    private final ChangeRecorder recorder;
    private final ReturnsTenantMirror mirror;

    public TemplateProvisioner(NamedParameterJdbcTemplate jdbc, TenantRegistry.Repository registry, ChangeRecorder recorder,
                               ReturnsTenantMirror mirror) {
        this.mirror = mirror;
        this.jdbc = jdbc;
        this.registry = registry;
        this.recorder = recorder;
    }

    /** Applies the template inside the caller's transaction (tenant sync) or a new one (API, reconciler). */
    @Transactional(propagation = Propagation.REQUIRED)
    public Map<String, Integer> apply(String tenantId, String reason) {
        TenantRegistry tenant = registry.findById(tenantId).orElseThrow(() -> new ApiException.NotFound("Tenant", tenantId));
        if (tenant.isTemplate()) {
            throw new ApiException.BusinessRule("TEMPLATE_TENANT", "The template cannot be applied to itself");
        }
        if (tenant.getStatus() != TenantRegistry.Status.ACTIVE) {
            throw new ApiException.BusinessRule("TENANT_NOT_ACTIVE", "Tenant " + tenant.getTenantCode() + " is " + tenant.getStatus());
        }
        mirror.syncAll();
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("t", tenantId).addValue("p", TenantRegistry.PLATFORM).addValue("by", BY);
        Map<String, Integer> counts = new LinkedHashMap<>();
        int total = 0;
        for (Map.Entry<String, String> s : STATEMENTS.entrySet()) {
            int n = jdbc.update(s.getValue(), params);
            counts.put(s.getKey(), n);
            total += n;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("masterType", "TEMPLATE");
        payload.put("key", tenant.getTenantCode());
        payload.put("action", "order.template.apply");
        payload.put("status", "ACTIVE");
        payload.put("reason", reason);
        payload.put("rowsAdded", total);
        payload.put("counts", counts);
        recorder.recordTenantEvent(tenantId, "OrderTemplateApplied", payload);
        log.info("Order template applied to tenant {} ({}): {} rows added {}", tenant.getTenantCode(), reason, total, counts);
        return counts;
    }
}
