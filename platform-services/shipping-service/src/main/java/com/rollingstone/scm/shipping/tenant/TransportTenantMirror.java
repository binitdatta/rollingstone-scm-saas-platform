package com.rollingstone.scm.shipping.tenant;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * scm_transportation_execution_db has its own tenant_registry (its tables reference it). This service owns both databases on
 * one MySQL server, so that copy is kept equal to scm_shipping_db.tenant_registry: after every tenant event (same
 * transaction) and once at start-up.
 */
@Component
public class TransportTenantMirror {

    private static final String SQL = """
            INSERT INTO scm_transportation_execution_db.tenant_registry (tenant_id, tenant_code, status, source_version, synchronized_at)
            SELECT tenant_id, tenant_code, status, source_version, synchronized_at FROM tenant_registry
            ON DUPLICATE KEY UPDATE tenant_code = VALUES(tenant_code), status = VALUES(status),
                                    source_version = VALUES(source_version), synchronized_at = VALUES(synchronized_at)""";

    private final JdbcTemplate jdbc;

    public TransportTenantMirror(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public int syncAll() {
        return jdbc.update(SQL);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void atStart() {
        syncAll();
    }
}
