-- Local profile only (db/seed-dev). Re-runnable: rows are inserted only when missing. Seeded rows have no outbox
-- events: they stand for data that existed before this service.
--
-- Both demo tenants get the platform's sales channels. ACME's WEB and CALL_CENTER channels ship from DC-CHI by default
-- (the Chicago DC in enterprise-service, where inventory-service holds ACME-US stock); GLOBEX's have no default.
-- There are no demo orders: the intern guide takes one through the call-center screen.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME', 'ACTIVE', 0),
  ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX', 'ACTIVE', 0);

INSERT INTO `sales_channel` (tenant_id, channel_code, channel_name, channel_type, default_facility_ref, status, lifecycle_status, created_by, updated_by)
  SELECT t.tenant_id, p.channel_code, p.channel_name, p.channel_type,
         CASE WHEN t.tenant_id = '7c9e6679-7425-40de-944b-e07fc1f90ae7' AND p.channel_code IN ('WEB', 'CALL_CENTER') THEN 'DC-CHI' END,
         'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed'
  FROM `sales_channel` p
  JOIN tenant_registry t ON t.tenant_id IN ('7c9e6679-7425-40de-944b-e07fc1f90ae7', '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f')
  WHERE p.tenant_id = '00000000-0000-0000-0000-000000000000' AND p.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `sales_channel` x WHERE x.tenant_id = t.tenant_id AND x.channel_code = p.channel_code);
