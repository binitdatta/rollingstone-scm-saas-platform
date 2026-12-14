-- Platform template: the profiles every tenant starts with (pseudo-tenant PLATFORM, ACTIVE).
-- Copied into each tenant by TemplateProvisioner when it becomes ACTIVE; tenants may add their own afterwards.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `handling_profile` (tenant_id, code, name, description, fragile, stackable, max_stack_count, requires_orientation, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'STANDARD', 'Standard', 'No special handling', FALSE, TRUE, NULL, FALSE, 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'FRAGILE', 'Fragile', 'Breakable: no drops, padded packing, at most 3 cartons high', TRUE, TRUE, 3, FALSE, 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'THIS_SIDE_UP', 'This side up', 'Liquids and appliances: keep upright, at most 4 high', FALSE, TRUE, 4, TRUE, 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'NON_STACKABLE', 'Do not stack', 'Nothing may be placed on top (soft or crushable goods)', FALSE, FALSE, NULL, FALSE, 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'HEAVY', 'Heavy', 'Over 25 kg: two-person or mechanical handling, at most 2 high', FALSE, TRUE, 2, FALSE, 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)');
INSERT INTO `temperature_profile` (tenant_id, code, name, description, minimum_c, maximum_c, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'AMBIENT', 'Ambient', 'Dry goods, normal warehouse temperature', 10.00, 30.00, 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'COOL', 'Cool', 'Chocolate, wine, some pharmaceuticals', 8.00, 15.00, 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'CHILLED', 'Chilled', 'Dairy, fresh meat, ready meals: cold chain', 2.00, 8.00, 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'FROZEN', 'Frozen', 'Frozen food and ice cream', -25.00, -18.00, 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)');
INSERT INTO `hazmat_profile` (tenant_id, code, name, description, un_number, hazard_class, packing_group, safety_document_ref, lifecycle_status, created_by, updated_by) VALUES
  ('00000000-0000-0000-0000-000000000000', 'PAINT_FLAMMABLE', 'Paint, flammable', 'Solvent-based paint and varnish', '1263', '3', 'III', 'SDS per product', 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'ETHANOL', 'Ethanol solution', 'Spirits above 70% vol, cleaning alcohol', '1170', '3', 'II', 'SDS per product', 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'AEROSOL', 'Aerosols, flammable', 'Spray cans', '1950', '2.1', NULL, 'SDS per product', 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'CORROSIVE_CLEANER', 'Corrosive liquid, n.o.s.', 'Drain and oven cleaners', '1760', '8', 'II', 'SDS per product', 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)'),
  ('00000000-0000-0000-0000-000000000000', 'LITHIUM_ION', 'Lithium ion batteries', 'Power banks and battery packs shipped on their own', '3480', '9', NULL, 'SDS per product', 'ACTIVE', 'system:item-template (V2)', 'system:item-template (V2)');
