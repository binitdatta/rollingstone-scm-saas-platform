-- Platform template: the customer groups every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add their own afterwards.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `customer_group` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'RETAIL_CONSUMER', 'Retail consumers', 'People buying for themselves: web shop, app, marketplace', 'ACTIVE', 'system:customer-template (V2)', 'system:customer-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'KEY_ACCOUNT', 'Key accounts', 'Large business customers with negotiated terms and service levels', 'ACTIVE', 'system:customer-template (V2)', 'system:customer-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'WHOLESALE', 'Wholesale & distribution', 'Distributors, cash & carry and resellers buying on credit', 'ACTIVE', 'system:customer-template (V2)', 'system:customer-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'MARKETPLACE', 'Marketplace partners', 'Platforms selling the tenant''s products to their own customers', 'ACTIVE', 'system:customer-template (V2)', 'system:customer-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'PUBLIC_SECTOR', 'Public sector', 'Schools, hospitals and agencies; usually tax exempt, purchase-order driven', 'ACTIVE', 'system:customer-template (V2)', 'system:customer-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'EMPLOYEE', 'Employees', 'Staff purchases at employee prices', 'ACTIVE', 'system:customer-template (V2)', 'system:customer-template (V2)');
