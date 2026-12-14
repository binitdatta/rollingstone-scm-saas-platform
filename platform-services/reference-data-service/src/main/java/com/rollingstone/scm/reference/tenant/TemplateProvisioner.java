package com.rollingstone.scm.reference.tenant;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.reference.change.ChangeRecorder;
import com.rollingstone.scm.reference.common.error.ApiException;

/**
 * Copies the platform template (every ACTIVE row of the PLATFORM pseudo-tenant) into a tenant, in one transaction.
 *
 * <p>Idempotent and additive: a row is copied only when the tenant has nothing with the same code (or ISO code,
 * locale tag, conversion pair ...), whatever its status. Re-applying therefore adds what the template gained since,
 * and never overwrites, re-activates or duplicates anything the tenant changed, deactivated or archived. References
 * between records are re-pointed by CODE to the tenant's own rows (ids differ per tenant).</p>
 *
 * <p>Plain SQL (INSERT ... SELECT) on purpose: ~700 rows per tenant in a handful of statements, no entity loading.</p>
 */
@Service
public class TemplateProvisioner {

    static final String BY = "system:template-provisioning";
    private static final Logger log = LoggerFactory.getLogger(TemplateProvisioner.class);

    /** Copy statements in dependency order; :t = target tenant, :p = PLATFORM, :by = audit name. */
    static final Map<String, String> STATEMENTS = new LinkedHashMap<>();

    static {
        STATEMENTS.put("country", """
                INSERT INTO country (tenant_id, code, name, description, iso2, iso3, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, s.iso2, s.iso3, 'ACTIVE', :by, :by FROM country s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM country x WHERE x.tenant_id = :t AND (x.code = s.code OR x.iso2 = s.iso2 OR x.iso3 = s.iso3))""");
        STATEMENTS.put("subdivision", """
                INSERT INTO subdivision (tenant_id, code, name, description, country_id, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, tc.id, 'ACTIVE', :by, :by FROM subdivision s
                  JOIN country pc ON pc.id = s.country_id
                  JOIN country tc ON tc.tenant_id = :t AND tc.code = pc.code
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM subdivision x WHERE x.tenant_id = :t AND x.code = s.code)""");
        STATEMENTS.put("tax_classification", """
                INSERT INTO tax_classification (tenant_id, code, name, description, country_id, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, tc.id, 'ACTIVE', :by, :by FROM tax_classification s
                  JOIN country pc ON pc.id = s.country_id
                  JOIN country tc ON tc.tenant_id = :t AND tc.code = pc.code
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM tax_classification x WHERE x.tenant_id = :t AND x.code = s.code)""");
        STATEMENTS.put("language", """
                INSERT INTO `language` (tenant_id, code, name, description, locale_tag, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, s.locale_tag, 'ACTIVE', :by, :by FROM `language` s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM `language` x WHERE x.tenant_id = :t AND (x.code = s.code OR x.locale_tag = s.locale_tag))""");
        STATEMENTS.put("currency", """
                INSERT INTO currency (tenant_id, code, name, description, iso_code, minor_units, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, s.iso_code, s.minor_units, 'ACTIVE', :by, :by FROM currency s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM currency x WHERE x.tenant_id = :t AND (x.code = s.code OR x.iso_code = s.iso_code))""");
        STATEMENTS.put("exchange_rate", """
                INSERT INTO exchange_rate (tenant_id, base_currency_id, quote_currency_id, rate_type, effective_at, rate, source,
                                           lifecycle_status, created_by, updated_by)
                SELECT :t, tb.id, tq.id, s.rate_type, s.effective_at, s.rate, s.source, 'ACTIVE', :by, :by FROM exchange_rate s
                  JOIN currency pb ON pb.id = s.base_currency_id
                  JOIN currency pq ON pq.id = s.quote_currency_id
                  JOIN currency tb ON tb.tenant_id = :t AND tb.code = pb.code
                  JOIN currency tq ON tq.tenant_id = :t AND tq.code = pq.code
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM exchange_rate x WHERE x.tenant_id = :t AND x.base_currency_id = tb.id
                                      AND x.quote_currency_id = tq.id AND x.rate_type = s.rate_type AND x.effective_at = s.effective_at)""");
        STATEMENTS.put("payment_term", """
                INSERT INTO payment_term (tenant_id, code, name, description, net_days, discount_days, discount_percent, lifecycle_status,
                                          created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, s.net_days, s.discount_days, s.discount_percent, 'ACTIVE', :by, :by FROM payment_term s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM payment_term x WHERE x.tenant_id = :t AND x.code = s.code)""");
        STATEMENTS.put("incoterm", """
                INSERT INTO incoterm (tenant_id, code, name, description, edition_year, transport_scope, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, s.edition_year, s.transport_scope, 'ACTIVE', :by, :by FROM incoterm s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM incoterm x WHERE x.tenant_id = :t AND x.code = s.code)""");
        STATEMENTS.put("uom_dimension", """
                INSERT INTO uom_dimension (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, 'ACTIVE', :by, :by FROM uom_dimension s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM uom_dimension x WHERE x.tenant_id = :t AND x.code = s.code)""");
        STATEMENTS.put("unit_of_measure", """
                INSERT INTO unit_of_measure (tenant_id, code, name, description, dimension_id, symbol, decimal_places, lifecycle_status,
                                             created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, td.id, s.symbol, s.decimal_places, 'ACTIVE', :by, :by FROM unit_of_measure s
                  JOIN uom_dimension pd ON pd.id = s.dimension_id
                  JOIN uom_dimension td ON td.tenant_id = :t AND td.code = pd.code
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM unit_of_measure x WHERE x.tenant_id = :t AND x.code = s.code)""");
        STATEMENTS.put("uom_conversion", """
                INSERT INTO uom_conversion (tenant_id, from_uom_id, to_uom_id, numerator, denominator, lifecycle_status, created_by, updated_by)
                SELECT :t, tf.id, tt.id, s.numerator, s.denominator, 'ACTIVE', :by, :by FROM uom_conversion s
                  JOIN unit_of_measure pf ON pf.id = s.from_uom_id
                  JOIN unit_of_measure pt ON pt.id = s.to_uom_id
                  JOIN unit_of_measure tf ON tf.tenant_id = :t AND tf.code = pf.code
                  JOIN unit_of_measure tt ON tt.tenant_id = :t AND tt.code = pt.code
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM uom_conversion x WHERE x.tenant_id = :t
                                      AND ((x.from_uom_id = tf.id AND x.to_uom_id = tt.id) OR (x.from_uom_id = tt.id AND x.to_uom_id = tf.id)))""");
        STATEMENTS.put("business_calendar", """
                INSERT INTO business_calendar (tenant_id, code, name, description, time_zone, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, s.time_zone, 'ACTIVE', :by, :by FROM business_calendar s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM business_calendar x WHERE x.tenant_id = :t AND x.code = s.code)""");
        STATEMENTS.put("calendar_weekday", """
                INSERT INTO calendar_weekday (tenant_id, calendar_id, weekday, working_day, lifecycle_status, created_by, updated_by)
                SELECT :t, tc.id, s.weekday, s.working_day, 'ACTIVE', :by, :by FROM calendar_weekday s
                  JOIN business_calendar pc ON pc.id = s.calendar_id
                  JOIN business_calendar tc ON tc.tenant_id = :t AND tc.code = pc.code
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM calendar_weekday x WHERE x.tenant_id = :t AND x.calendar_id = tc.id AND x.weekday = s.weekday)""");
        STATEMENTS.put("calendar_exception", """
                INSERT INTO calendar_exception (tenant_id, calendar_id, exception_date, working_day, reason, lifecycle_status, created_by, updated_by)
                SELECT :t, tc.id, s.exception_date, s.working_day, s.reason, 'ACTIVE', :by, :by FROM calendar_exception s
                  JOIN business_calendar pc ON pc.id = s.calendar_id
                  JOIN business_calendar tc ON tc.tenant_id = :t AND tc.code = pc.code
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM calendar_exception x WHERE x.tenant_id = :t AND x.calendar_id = tc.id
                                      AND x.exception_date = s.exception_date)""");
        STATEMENTS.put("reason_category", """
                INSERT INTO reason_category (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, 'ACTIVE', :by, :by FROM reason_category s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM reason_category x WHERE x.tenant_id = :t AND x.code = s.code)""");
        STATEMENTS.put("reason_code", """
                INSERT INTO reason_code (tenant_id, code, name, description, category_id, approval_required, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, tc.id, s.approval_required, 'ACTIVE', :by, :by FROM reason_code s
                  JOIN reason_category pc ON pc.id = s.category_id
                  JOIN reason_category tc ON tc.tenant_id = :t AND tc.code = pc.code
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM reason_code x WHERE x.tenant_id = :t AND x.code = s.code)""");
        STATEMENTS.put("document_type", """
                INSERT INTO document_type (tenant_id, code, name, description, retention_days, lifecycle_status, created_by, updated_by)
                SELECT :t, s.code, s.name, s.description, s.retention_days, 'ACTIVE', :by, :by FROM document_type s
                 WHERE s.tenant_id = :p AND s.lifecycle_status = 'ACTIVE'
                   AND NOT EXISTS (SELECT 1 FROM document_type x WHERE x.tenant_id = :t AND x.code = s.code)""");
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
        payload.put("referenceType", "TEMPLATE");
        payload.put("key", tenant.getTenantCode());
        payload.put("action", "reference.template.apply");
        payload.put("status", "ACTIVE");
        payload.put("reason", reason);
        payload.put("rowsAdded", total);
        payload.put("counts", counts);
        recorder.recordTenantEvent(tenantId, "ReferenceTemplateApplied", payload);
        log.info("Reference template applied to tenant {} ({}): {} rows added {}", tenant.getTenantCode(), reason, total, counts);
        return counts;
    }
}
