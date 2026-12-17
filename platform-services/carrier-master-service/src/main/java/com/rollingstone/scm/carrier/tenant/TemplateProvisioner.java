package com.rollingstone.scm.carrier.tenant;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.carrier.change.ChangeRecorder;
import com.rollingstone.scm.carrier.common.error.ApiException;

/**
 * Copies the platform template (every ACTIVE equipment type and accessorial type of the PLATFORM pseudo-tenant) into a
 * tenant, in one transaction. Carriers, zones, lanes, contracts and rates are never in the template: every tenant
 * negotiates its own.
 *
 * <p>Idempotent and additive: a row is copied only when the tenant has nothing with the same code, whatever its status. Re-applying therefore adds what the template gained since,
 * and never overwrites, re-activates or duplicates anything the tenant changed, deactivated or archived. References
 * between records are re-pointed by CODE to the tenant's own rows (ids differ per tenant).</p>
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
        STATEMENTS.put("carrier_equipment_type", """
                INSERT INTO `carrier_equipment_type` (tenant_id, code, name, description, max_payload_kg, max_cube_m3, temperature_controlled,
                                                      lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, s.max_payload_kg, s.max_cube_m3, s.temperature_controlled, 'ACTIVE', :by, :by
                  FROM `carrier_equipment_type` s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM `carrier_equipment_type` x WHERE x.tenant_id = :t AND x.code = s.code)""");
        STATEMENTS.put("accessorial_type", """
                INSERT INTO `accessorial_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, 'ACTIVE', :by, :by FROM `accessorial_type` s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM `accessorial_type` x WHERE x.tenant_id = :t AND x.code = s.code)""");
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final TenantRegistry.Repository registry;
    private final ChangeRecorder recorder;

    public TemplateProvisioner(NamedParameterJdbcTemplate jdbc, TenantRegistry.Repository registry, ChangeRecorder recorder) {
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
        payload.put("action", "carrier.template.apply");
        payload.put("status", "ACTIVE");
        payload.put("reason", reason);
        payload.put("rowsAdded", total);
        payload.put("counts", counts);
        recorder.recordTenantEvent(tenantId, "CarrierTemplateApplied", payload);
        log.info("Carrier template applied to tenant {} ({}): {} rows added {}", tenant.getTenantCode(), reason, total, counts);
        return counts;
    }
}
