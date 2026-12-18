-- Platform template: the purchase order types every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add or change their own afterwards.
-- requires_approval: submitted orders wait for an approver who is neither the buyer nor the submitter.
-- approval_threshold: above this grand total a second approval by a procurement manager is needed (NULL = never).
-- over/under_receipt_pct: how far receipts may differ from the ordered quantity; allow_over_receipt: whether more than
-- the over-receipt tolerance is still accepted (as an OVERAGE discrepancy) or refused.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `purchase_order_type` (tenant_id, code, name, requires_approval, allow_over_receipt, approval_threshold, over_receipt_pct, under_receipt_pct, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'STANDARD', 'Standard purchase order', 1, 0, 25000, 5, 5, 'ACTIVE', 'system:purchase-order-template (V2)', 'system:purchase-order-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'REPLENISHMENT', 'Stock replenishment under a supplier contract', 1, 1, 50000, 10, 10, 'ACTIVE', 'system:purchase-order-template (V2)', 'system:purchase-order-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'SPOT', 'One-off purchase outside the usual sources', 1, 0, 5000, 0, 0, 'ACTIVE', 'system:purchase-order-template (V2)', 'system:purchase-order-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'SAMPLE', 'Samples and trial quantities (no approval)', 0, 0, NULL, 0, 0, 'ACTIVE', 'system:purchase-order-template (V2)', 'system:purchase-order-template (V2)');
