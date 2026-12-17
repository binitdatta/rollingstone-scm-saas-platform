-- Platform template: the zone, location and equipment types every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add their own afterwards.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `zone_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'RECEIVING', 'Receiving', 'Dock-to-stock area where inbound loads are checked in', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'RESERVE', 'Reserve storage', 'Full pallets and overstock that replenish the pick faces', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'FORWARD_PICK', 'Forward pick', 'Pick faces close to packing, replenished from reserve', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'PACKING', 'Packing', 'Pack stations where orders are packed and labelled', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'STAGING', 'Outbound staging', 'Packed orders and pallets waiting at the dock doors', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'SHIPPING', 'Shipping', 'Loading area in front of the outbound doors', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'QUARANTINE', 'Quarantine', 'Stock on hold: damaged, recalled or waiting for quality release', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'RETURNS', 'Returns processing', 'Customer returns being inspected and graded', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'VALUE_ADDED', 'Value-added services', 'Kitting, relabelling, gift wrap and other light assembly', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)');
INSERT INTO `location_type` (tenant_id, code, name, description, pickable, reservable, mixed_item_allowed, mixed_lot_allowed, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'PALLET_RACK', 'Pallet rack position', 'One pallet in a selective or drive-in rack (reserve)', FALSE, TRUE, FALSE, FALSE, 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'BULK_FLOOR', 'Bulk floor lane', 'Block-stacked pallets on the floor', TRUE, TRUE, FALSE, TRUE, 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'CARTON_FLOW', 'Carton flow lane', 'Gravity flow lane for case picking', TRUE, TRUE, FALSE, TRUE, 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'SHELF_BIN', 'Shelf bin', 'Small-parts bin for each picking', TRUE, TRUE, TRUE, TRUE, 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'DOCK_STAGING', 'Dock staging spot', 'Floor spot near a door for inbound or outbound pallets', FALSE, FALSE, TRUE, TRUE, 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'QUARANTINE', 'Quarantine cage', 'Stock on hold; never picked or allocated', FALSE, FALSE, TRUE, TRUE, 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)');
INSERT INTO `equipment_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'COUNTERBALANCE', 'Counterbalance forklift', 'Loading and unloading trailers', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'REACH_TRUCK', 'Reach truck', 'Narrow-aisle putaway and retrieval up to 11 m', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'PALLET_JACK', 'Electric pallet jack', 'Horizontal pallet moves on the floor', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'ORDER_PICKER', 'Order picker', 'Raises the operator to pick cases from upper levels', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'CONVEYOR', 'Conveyor', 'Fixed conveyor line between pick, pack and ship', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'AMR', 'Autonomous mobile robot', 'Goods-to-person or follow-me picking robot', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'RF_SCANNER', 'RF scanner', 'Handheld barcode terminal', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'LABEL_PRINTER', 'Label printer', 'Thermal printer for carton, pallet and shipping labels', 'ACTIVE', 'system:warehouse-template (V2)', 'system:warehouse-template (V2)');
