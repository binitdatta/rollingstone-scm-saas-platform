-- Platform template: the sales channels every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add or change their own afterwards.
-- No default ship-from facility here: facility codes belong to a tenant.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `sales_channel` (tenant_id, channel_code, channel_name, channel_type, default_facility_ref, status, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'WEB', 'Web shop', 'WEB', NULL, 'OPEN', 'ACTIVE', 'system:order-template (V2)', 'system:order-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'CALL_CENTER', 'Customer service by phone', 'CALL_CENTER', NULL, 'OPEN', 'ACTIVE', 'system:order-template (V2)', 'system:order-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'B2B', 'Business customers (portal and account managers)', 'B2B', NULL, 'OPEN', 'ACTIVE', 'system:order-template (V2)', 'system:order-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'STORE', 'Orders taken in a store', 'STORE', NULL, 'OPEN', 'ACTIVE', 'system:order-template (V2)', 'system:order-template (V2)');
