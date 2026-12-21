-- Local profile only (db/seed-dev). Re-runnable: rows are inserted only when missing. Seeded rows have no outbox
-- events: they stand for data that existed before this service.
--
-- Both demo tenants are registered in both databases (scm_picking_db is migrated first) and get the platform's pick
-- strategy. ACME also gets DC-CHI-DISCRETE for the Chicago DC: picked totes go to the outbound staging lane
-- WH-CHI-STG-OUT-STG-01 (warehouse-config-service). There are no demo outbound orders: they arrive from
-- order-management-service when an order is released.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME', 'ACTIVE', 0),
  ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX', 'ACTIVE', 0);

INSERT IGNORE INTO scm_picking_db.tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME', 'ACTIVE', 0),
  ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX', 'ACTIVE', 0);

INSERT INTO scm_picking_db.`pick_strategy` (tenant_id, facility_ref, code, name, method, container_type, staging_location_ref, rules, version,
                                            lifecycle_status, created_by, updated_by)
  SELECT t.tenant_id, NULL, p.code, p.name, p.method, p.container_type, NULL, NULL, 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed'
  FROM scm_picking_db.`pick_strategy` p
  JOIN scm_picking_db.tenant_registry t ON t.tenant_id IN ('7c9e6679-7425-40de-944b-e07fc1f90ae7', '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f')
  WHERE p.tenant_id = '00000000-0000-0000-0000-000000000000' AND p.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM scm_picking_db.`pick_strategy` x WHERE x.tenant_id = t.tenant_id AND x.code = p.code);

INSERT INTO scm_picking_db.`pick_strategy` (tenant_id, facility_ref, code, name, method, container_type, staging_location_ref, rules, version,
                                            lifecycle_status, created_by, updated_by)
  SELECT '7c9e6679-7425-40de-944b-e07fc1f90ae7', 'DC-CHI', 'DC-CHI-DISCRETE', 'Chicago DC: one order at a time, totes to outbound staging', 'DISCRETE', 'TOTE',
         'WH-CHI-STG-OUT-STG-01', NULL, 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed'
  FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM scm_picking_db.`pick_strategy` x WHERE x.tenant_id = '7c9e6679-7425-40de-944b-e07fc1f90ae7' AND x.code = 'DC-CHI-DISCRETE');
