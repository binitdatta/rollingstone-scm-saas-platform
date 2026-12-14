-- Platform template: the supplier categories every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add their own afterwards.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `supplier_category` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'RAW_MATERIALS', 'Raw materials', 'Ingredients, chemicals, metals and other inputs to production', 'ACTIVE', 'system:supplier-template (V2)', 'system:supplier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'PACKAGING', 'Packaging', 'Cartons, cans, bottles, labels, pallets and wrap', 'ACTIVE', 'system:supplier-template (V2)', 'system:supplier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'FINISHED_GOODS', 'Finished goods', 'Brand owners and distributors selling ready-to-sell products', 'ACTIVE', 'system:supplier-template (V2)', 'system:supplier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'CONTRACT_MANUFACTURING', 'Contract manufacturing', 'Makes or fills the tenant''s own-brand products', 'ACTIVE', 'system:supplier-template (V2)', 'system:supplier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'MRO', 'Maintenance, repair & operations', 'Spare parts, tools, fasteners, lubricants and consumables', 'ACTIVE', 'system:supplier-template (V2)', 'system:supplier-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'LOGISTICS_SERVICES', 'Logistics services', 'Carriers, forwarders and 3PL warehouses', 'ACTIVE', 'system:supplier-template (V2)', 'system:supplier-template (V2)');
