-- Platform template: the return policies every tenant starts with (pseudo-tenant PLATFORM, ACTIVE), copied into each
-- tenant by TemplateProvisioner; tenants change or add their own afterwards. channel NULL = every channel without its own.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `return_policy` (tenant_id, policy_code, policy_name, channel, return_days, auto_approve_limit, limit_currency, restocking_fee_pct, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'STANDARD', 'Standard returns: 30 days, no fee', NULL, 30, 500, 'USD', 0, 'ACTIVE', 'system:returns-template (V2)', 'system:returns-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'B2B', 'Business customers: 14 days, 15 % restocking fee', 'B2B', 14, 1000, 'USD', 15, 'ACTIVE', 'system:returns-template (V2)', 'system:returns-template (V2)');
