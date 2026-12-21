-- Platform template: the pick strategy every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add or change their own afterwards.
-- DISCRETE: one outbound order per pick run, one pick work per source location, walked in location order; the picker
-- fills totes. No facility and no staging location: those belong to a tenant (a tenant adds a strategy per facility).
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `pick_strategy` (tenant_id, facility_ref, code, name, method, container_type, staging_location_ref, rules, version,
                             lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', NULL, 'DISCRETE', 'One order at a time, location by location', 'DISCRETE', 'TOTE', NULL, NULL, 1, 'ACTIVE', 'system:outbound-template (V2)', 'system:outbound-template (V2)');
