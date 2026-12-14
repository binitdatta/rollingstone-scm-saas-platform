package com.rollingstone.scm.enterprise.tenant;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Safety net: every few minutes (and shortly after start) provisions ACTIVE tenants that have no enterprise data at
 * all - e.g. tenants registered by the local seed, or a provisioning that failed and was rolled back. Each tenant in
 * its own transaction, so one failure does not block the others.
 */
@Component
public class TemplateReconciler {

    private static final Logger log = LoggerFactory.getLogger(TemplateReconciler.class);

    private final JdbcTemplate jdbc;
    private final TemplateProvisioner provisioner;
    private final TransactionTemplate tx;

    public TemplateReconciler(JdbcTemplate jdbc, TemplateProvisioner provisioner, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.provisioner = provisioner;
        this.tx = tx;
    }

    @Scheduled(initialDelayString = "${scm.template.reconcile-initial-delay:10s}", fixedDelayString = "${scm.template.reconcile-interval:5m}")
    public void reconcile() {
        List<String> missing = jdbc.queryForList("""
                SELECT t.tenant_id FROM tenant_registry t
                 WHERE t.status = 'ACTIVE' AND t.tenant_id <> ?
                   AND NOT EXISTS (SELECT 1 FROM organization_type o WHERE o.tenant_id = t.tenant_id)
                   AND NOT EXISTS (SELECT 1 FROM facility_type f WHERE f.tenant_id = t.tenant_id)""", String.class, TenantRegistry.PLATFORM);
        for (String tenantId : missing) {
            try {
                tx.executeWithoutResult(s -> provisioner.apply(tenantId, "reconciler: active tenant without enterprise data"));
            } catch (RuntimeException e) {
                log.warn("Provisioning tenant {} failed: {}", tenantId, e.toString());
            }
        }
    }
}
