-- Platform template: the stock statuses every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add their own afterwards.
-- allocatable: orders may reserve stock in this status. sellable: counts as available to promise (ATP).
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `stock_status` (tenant_id, status_code, description, allocatable, sellable, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'AVAILABLE', 'Good stock, free to reserve and sell', 1, 1, 'ACTIVE', 'system:inventory-template (V2)', 'system:inventory-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'QC_HOLD', 'Waiting for quality inspection (e.g. after receipt)', 0, 0, 'ACTIVE', 'system:inventory-template (V2)', 'system:inventory-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'DAMAGED', 'Damaged: not for sale; repair, return or scrap', 0, 0, 'ACTIVE', 'system:inventory-template (V2)', 'system:inventory-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'QUARANTINE', 'Blocked pending investigation (contamination, recall, customs)', 0, 0, 'ACTIVE', 'system:inventory-template (V2)', 'system:inventory-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'EXPIRED', 'Past its expiry date: not for sale', 0, 0, 'ACTIVE', 'system:inventory-template (V2)', 'system:inventory-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'RETURNED', 'Customer return waiting for grading', 0, 0, 'ACTIVE', 'system:inventory-template (V2)', 'system:inventory-template (V2)');
