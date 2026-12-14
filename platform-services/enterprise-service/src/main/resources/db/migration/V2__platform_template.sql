-- Platform template: the vocabularies every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add their own afterwards.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `organization_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'DIVISION', 'Division', 'A major part of the business, often per continent or product line', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'REGION', 'Region', 'A geographic management unit', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'OPERATIONS', 'Operations', 'Runs warehouses, plants and transport', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'SALES', 'Sales organization', 'Sells to customers (MDM-007)', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'PROCUREMENT', 'Purchasing organization', 'Buys from suppliers (MDM-008)', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'LOGISTICS', 'Logistics', 'Plans and buys transport', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'PLANNING', 'Planning', 'Demand and supply planning', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'SHARED_SERVICES', 'Shared services', 'Finance, HR, IT for the group', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)');
INSERT INTO `facility_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'DC', 'Distribution center', 'Stores and ships to stores or other DCs', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'WAREHOUSE', 'Warehouse', 'General storage', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'FULFILLMENT_CENTER', 'Fulfillment center', 'Picks and ships consumer orders', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'CROSS_DOCK', 'Cross-dock', 'Flow-through, no storage', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'STORE', 'Store', 'Retail outlet', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'DARK_STORE', 'Dark store', 'Store-like site for online orders only', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'PLANT', 'Plant', 'Manufacturing site', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'RETURNS_CENTER', 'Returns center', 'Receives, inspects and dispositions returns', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'OFFICE', 'Office', 'No inventory', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)');
INSERT INTO `capability` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'AMBIENT_STORAGE', 'Ambient storage', 'Room temperature', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'COLD_STORAGE', 'Cold storage', 'Chilled, typically 2-8 °C', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'FROZEN_STORAGE', 'Frozen storage', 'Typically -25 to -18 °C', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'HAZMAT', 'Hazardous materials', 'Licensed for dangerous goods', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'CROSS_DOCKING', 'Cross-docking', 'Receive and ship without put-away', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'PICK_PACK', 'Pick and pack', 'Each picking for orders', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'ECOMMERCE_FULFILLMENT', 'E-commerce fulfillment', 'Consumer parcel orders', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'RETURNS_PROCESSING', 'Returns processing', 'Inspect, refurbish, restock', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'KITTING', 'Kitting', 'Build kits and bundles', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'BONDED_STORAGE', 'Bonded storage', 'Goods held before customs duty is paid', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'PARCEL_SHIPPING', 'Parcel shipping', 'Small parcel carriers', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'LTL_SHIPPING', 'LTL / FTL shipping', 'Truckload and less-than-truckload', 'ACTIVE', 'system:enterprise-template (V2)', 'system:enterprise-template (V2)');
