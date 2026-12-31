package com.rollingstone.scm.warehouseoutbound.tenant;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * scm_picking_db has its own tenant_registry (its tables reference it). This service owns both databases on one MySQL
 * server, so the picking copy is kept equal to scm_warehouse_outbound_order_db.tenant_registry: after every tenant
 * event and before the template is applied (same transaction), and once at start-up.
 */
@Component
public class PickingTenantMirror {

    private static final String SQL = """
            INSERT INTO %s.tenant_registry (tenant_id, tenant_code, status, source_version, synchronized_at)
            SELECT tenant_id, tenant_code, status, source_version, synchronized_at FROM tenant_registry
            ON DUPLICATE KEY UPDATE tenant_code = VALUES(tenant_code), status = VALUES(status),
                                    source_version = VALUES(source_version), synchronized_at = VALUES(synchronized_at)""";

    private final JdbcTemplate jdbc;

    public PickingTenantMirror(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public int syncAll() {
        jdbc.update(SQL.formatted("scm_wave_db"));
        return jdbc.update(SQL.formatted("scm_picking_db"));
    }

    @EventListener(ApplicationReadyEvent.class)
    public void atStart() {
        syncAll();
    }
}
