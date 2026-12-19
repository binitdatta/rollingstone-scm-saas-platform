-- Platform template: the inbound order types every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add or change their own afterwards.
-- requires_asn: an inbound order of this type is built from an ASN only (not straight from a purchase order).
-- putaway_required: accepted stock gets putaway tasks from the receiving location to storage.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `inbound_order_type` (tenant_id, code, name, requires_asn, putaway_required, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'STANDARD', 'Supplier delivery, with or without an ASN', 0, 1, 'ACTIVE', 'system:inbound-template (V2)', 'system:inbound-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'ASN_REQUIRED', 'Supplier delivery announced by an ASN', 1, 1, 'ACTIVE', 'system:inbound-template (V2)', 'system:inbound-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'DIRECT', 'Received straight into its final location (no putaway)', 0, 0, 'ACTIVE', 'system:inbound-template (V2)', 'system:inbound-template (V2)');
