-- Platform template: the store formats every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add their own afterwards.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `store_format` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'HYPERMARKET', 'Hypermarket', 'Over 8,000 m² of food and non-food under one roof, usually out of town with a large car park', 'ACTIVE', 'system:store-template (V2)', 'system:store-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'SUPERMARKET', 'Supermarket', 'A full grocery range on 1,500-5,000 m², the weekly shop', 'ACTIVE', 'system:store-template (V2)', 'system:store-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'CONVENIENCE', 'Convenience store', 'Under 300 m², long opening hours, top-up shopping and food to go', 'ACTIVE', 'system:store-template (V2)', 'system:store-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'EXPRESS', 'Express / city store', 'A small city-centre store with a narrow range and frequent deliveries', 'ACTIVE', 'system:store-template (V2)', 'system:store-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'DARK_STORE', 'Dark store', 'Closed to shoppers: picks online orders only, for delivery or collection', 'ACTIVE', 'system:store-template (V2)', 'system:store-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'OUTLET', 'Outlet', 'Sells end-of-line and surplus stock at a discount', 'ACTIVE', 'system:store-template (V2)', 'system:store-template (V2)');
