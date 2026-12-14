-- Local profile only (db/seed-dev). Re-runnable: every insert skips rows that already exist, so edits made through
-- the API survive a re-run. Seeded rows have no history/outbox events: they stand for data that existed before this
-- service. Facility and stock-owner codes match enterprise-service's demo data (DC-CHI, ACME-US ...), unit and
-- document-type codes match reference-data-service (EA, SDS ...). Barcodes use GS1's example company prefix 0614141.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME', 'ACTIVE', 0),
  ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX', 'ACTIVE', 0);

-- ======================================================================== ACME
SET @t = '7c9e6679-7425-40de-944b-e07fc1f90ae7';
-- profiles from the platform template (what TemplateProvisioner would copy)
INSERT INTO `handling_profile` (tenant_id, code, name, description, fragile, stackable, max_stack_count, requires_orientation, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, s.fragile, s.stackable, s.max_stack_count, s.requires_orientation, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `handling_profile` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `handling_profile` x WHERE x.tenant_id = @t AND x.code = s.code);
INSERT INTO `temperature_profile` (tenant_id, code, name, description, minimum_c, maximum_c, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, s.minimum_c, s.maximum_c, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `temperature_profile` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `temperature_profile` x WHERE x.tenant_id = @t AND x.code = s.code);
INSERT INTO `hazmat_profile` (tenant_id, code, name, description, un_number, hazard_class, packing_group, safety_document_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, s.un_number, s.hazard_class, s.packing_group, s.safety_document_ref, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `hazmat_profile` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `hazmat_profile` x WHERE x.tenant_id = @t AND x.code = s.code);
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'GROCERY', 'Grocery', NULL, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'GROCERY');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'DAIRY', 'Dairy', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'GROCERY') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'DAIRY');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'MILK', 'Milk', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'DAIRY') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'MILK');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'BEVERAGES', 'Beverages', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'GROCERY') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'BEVERAGES');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'SOFT_DRINKS', 'Soft drinks', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'BEVERAGES') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'SOFT_DRINKS');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'FROZEN', 'Frozen', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'GROCERY') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'FROZEN');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'ICE_CREAM', 'Ice cream', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'FROZEN') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'ICE_CREAM');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'HOME', 'Home', NULL, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'HOME');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'DECORATING', 'Decorating', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'HOME') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'DECORATING');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'INTERIOR_PAINT', 'Interior paint', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'DECORATING') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'INTERIOR_PAINT');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'CLEANING', 'Cleaning', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'HOME') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'CLEANING');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'SURFACE_CARE', 'Surface care', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'CLEANING') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'SURFACE_CARE');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'GIFT_SETS', 'Bundles & gift sets', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'HOME') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'GIFT_SETS');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'ELECTRONICS', 'Electronics', NULL, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'ELECTRONICS');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'POWER', 'Power', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'ELECTRONICS') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'POWER');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'POWER_BANKS', 'Power banks', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'POWER') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'POWER_BANKS');
INSERT INTO `brand` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @t, 'ACME_FRESH', 'Acme Fresh (own label)', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `brand` WHERE tenant_id = @t AND code = 'ACME_FRESH');
INSERT INTO `brand` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @t, 'FIZZ', 'Fizz', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `brand` WHERE tenant_id = @t AND code = 'FIZZ');
INSERT INTO `brand` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @t, 'POLAR', 'Polar', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `brand` WHERE tenant_id = @t AND code = 'POLAR');
INSERT INTO `brand` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @t, 'BRIGHTWALL', 'Brightwall', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `brand` WHERE tenant_id = @t AND code = 'BRIGHTWALL');
INSERT INTO `brand` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @t, 'SPARKLE', 'Sparkle', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `brand` WHERE tenant_id = @t AND code = 'SPARKLE');
INSERT INTO `brand` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @t, 'VOLTA', 'Volta', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `brand` WHERE tenant_id = @t AND code = 'VOLTA');
INSERT INTO `product` (tenant_id, code, name, description, category_id, brand_id, product_type, lifecycle_status, created_by, updated_by)
  SELECT @t, 'MILK-WHOLE', 'Whole milk', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'MILK') x), (SELECT id FROM (SELECT id FROM `brand` WHERE tenant_id = @t AND code = 'ACME_FRESH') x), 'FRESH', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE tenant_id = @t AND code = 'MILK-WHOLE');
INSERT INTO `product` (tenant_id, code, name, description, category_id, brand_id, product_type, lifecycle_status, created_by, updated_by)
  SELECT @t, 'COLA', 'Fizz Cola', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'SOFT_DRINKS') x), (SELECT id FROM (SELECT id FROM `brand` WHERE tenant_id = @t AND code = 'FIZZ') x), 'GROCERY', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE tenant_id = @t AND code = 'COLA');
INSERT INTO `product` (tenant_id, code, name, description, category_id, brand_id, product_type, lifecycle_status, created_by, updated_by)
  SELECT @t, 'ICE-CREAM-VANILLA', 'Polar vanilla ice cream', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'ICE_CREAM') x), (SELECT id FROM (SELECT id FROM `brand` WHERE tenant_id = @t AND code = 'POLAR') x), 'FROZEN_FOOD', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE tenant_id = @t AND code = 'ICE-CREAM-VANILLA');
INSERT INTO `product` (tenant_id, code, name, description, category_id, brand_id, product_type, lifecycle_status, created_by, updated_by)
  SELECT @t, 'PAINT-INTERIOR-MATT', 'Brightwall interior matt', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'INTERIOR_PAINT') x), (SELECT id FROM (SELECT id FROM `brand` WHERE tenant_id = @t AND code = 'BRIGHTWALL') x), 'HOUSEHOLD_CHEMICALS', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE tenant_id = @t AND code = 'PAINT-INTERIOR-MATT');
INSERT INTO `product` (tenant_id, code, name, description, category_id, brand_id, product_type, lifecycle_status, created_by, updated_by)
  SELECT @t, 'MULTI-SURFACE-CLEANER', 'Sparkle multi-surface cleaner', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'SURFACE_CARE') x), (SELECT id FROM (SELECT id FROM `brand` WHERE tenant_id = @t AND code = 'SPARKLE') x), 'HOUSEHOLD_CHEMICALS', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE tenant_id = @t AND code = 'MULTI-SURFACE-CLEANER');
INSERT INTO `product` (tenant_id, code, name, description, category_id, brand_id, product_type, lifecycle_status, created_by, updated_by)
  SELECT @t, 'MICROFIBER-CLOTH', 'Sparkle microfiber cloth', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'SURFACE_CARE') x), (SELECT id FROM (SELECT id FROM `brand` WHERE tenant_id = @t AND code = 'SPARKLE') x), 'GENERAL_MERCHANDISE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE tenant_id = @t AND code = 'MICROFIBER-CLOTH');
INSERT INTO `product` (tenant_id, code, name, description, category_id, brand_id, product_type, lifecycle_status, created_by, updated_by)
  SELECT @t, 'POWER-BANK', 'Volta power bank', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'POWER_BANKS') x), (SELECT id FROM (SELECT id FROM `brand` WHERE tenant_id = @t AND code = 'VOLTA') x), 'ELECTRONICS', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE tenant_id = @t AND code = 'POWER-BANK');
INSERT INTO `product` (tenant_id, code, name, description, category_id, brand_id, product_type, lifecycle_status, created_by, updated_by)
  SELECT @t, 'HOME-BUNDLES', 'Acme home bundles', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'GIFT_SETS') x), NULL, 'GENERAL_MERCHANDISE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE tenant_id = @t AND code = 'HOME-BUNDLES');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'MILK-WHOLE-1L', 'Whole milk 1 L', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'MILK-WHOLE') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'THIS_SIDE_UP') x), (SELECT id FROM (SELECT id FROM `temperature_profile` WHERE tenant_id = @t AND code = 'CHILLED') x), NULL, TRUE, FALSE, FALSE, 14, 7, 'FEFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'MILK-WHOLE-2L', 'Whole milk 2 L', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'MILK-WHOLE') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'THIS_SIDE_UP') x), (SELECT id FROM (SELECT id FROM `temperature_profile` WHERE tenant_id = @t AND code = 'CHILLED') x), NULL, TRUE, FALSE, FALSE, 14, 7, 'FEFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-2L');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'COLA-330-CAN', 'Fizz Cola can 330 ml', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'COLA') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'STANDARD') x), (SELECT id FROM (SELECT id FROM `temperature_profile` WHERE tenant_id = @t AND code = 'AMBIENT') x), NULL, TRUE, FALSE, FALSE, 270, 60, 'FIFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'COLA-ZERO-330-CAN', 'Fizz Cola Zero can 330 ml', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'COLA') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'STANDARD') x), (SELECT id FROM (SELECT id FROM `temperature_profile` WHERE tenant_id = @t AND code = 'AMBIENT') x), NULL, TRUE, FALSE, FALSE, 270, 60, 'FIFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'COLA-ZERO-330-CAN');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'ICECREAM-VANILLA-500ML', 'Polar vanilla 500 ml', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'ICE-CREAM-VANILLA') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'NON_STACKABLE') x), (SELECT id FROM (SELECT id FROM `temperature_profile` WHERE tenant_id = @t AND code = 'FROZEN') x), NULL, TRUE, FALSE, FALSE, 365, 90, 'FEFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'ICECREAM-VANILLA-500ML');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'PAINT-WHITE-1L', 'Brightwall matt white 1 L', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'PAINT-INTERIOR-MATT') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'THIS_SIDE_UP') x), NULL, (SELECT id FROM (SELECT id FROM `hazmat_profile` WHERE tenant_id = @t AND code = 'PAINT_FLAMMABLE') x), TRUE, FALSE, FALSE, 730, NULL, 'FIFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'PAINT-WHITE-5L', 'Brightwall matt white 5 L', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'PAINT-INTERIOR-MATT') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'HEAVY') x), NULL, (SELECT id FROM (SELECT id FROM `hazmat_profile` WHERE tenant_id = @t AND code = 'PAINT_FLAMMABLE') x), TRUE, FALSE, FALSE, 730, NULL, 'FIFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'CLEANER-500ML', 'Sparkle multi-surface 500 ml', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'MULTI-SURFACE-CLEANER') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'THIS_SIDE_UP') x), NULL, NULL, TRUE, FALSE, FALSE, 1095, NULL, 'FIFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'CLEANER-500ML');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'CLOTH-MICROFIBER-3PK', 'Sparkle microfiber cloth 3-pack', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'MICROFIBER-CLOTH') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'STANDARD') x), NULL, NULL, FALSE, FALSE, FALSE, NULL, NULL, 'FIFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'CLOTH-MICROFIBER-3PK');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'POWERBANK-10K', 'Volta power bank 10,000 mAh', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'POWER-BANK') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'FRAGILE') x), NULL, (SELECT id FROM (SELECT id FROM `hazmat_profile` WHERE tenant_id = @t AND code = 'LITHIUM_ION') x), FALSE, TRUE, FALSE, NULL, NULL, 'FIFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'KIT-SPRING-CLEAN', 'Spring clean kit', '2 cleaners and a cloth 3-pack, assembled in the DC', (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'HOME-BUNDLES') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'STANDARD') x), NULL, NULL, FALSE, FALSE, FALSE, NULL, NULL, 'FIFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'KIT-MOVE-IN', 'Move-in bundle', 'A spring clean kit and two litres of white paint', (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'HOME-BUNDLES') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'HEAVY') x), NULL, NULL, FALSE, FALSE, FALSE, NULL, NULL, 'FIFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'KIT-MOVE-IN');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'COLA-CHERRY-330-CAN', 'Fizz Cola Cherry can 330 ml', 'New flavour, waiting for approval', (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'COLA') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'STANDARD') x), (SELECT id FROM (SELECT id FROM `temperature_profile` WHERE tenant_id = @t AND code = 'AMBIENT') x), NULL, TRUE, FALSE, FALSE, 270, 60, 'FIFO', 'DRAFT', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'COLA-CHERRY-330-CAN');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'MILK-OAT-1L', 'Oat drink 1 L', 'Draft without packaging: cannot be approved yet', (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'MILK-WHOLE') x), 'EA', NULL, (SELECT id FROM (SELECT id FROM `temperature_profile` WHERE tenant_id = @t AND code = 'CHILLED') x), NULL, TRUE, FALSE, FALSE, 60, NULL, 'FEFO', 'DRAFT', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'MILK-OAT-1L');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x), 'EA', 'EACH', 1, 75, 75, 200, 1080, 1030, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x), 'CS12', 'CASE', 12, 310, 235, 210, 13500, 12360, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x) AND package_code = 'CS12');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x), 'PL720', 'PALLET', 720, 1200, 800, 1350, 835000, 741600, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x) AND package_code = 'PL720');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-2L') x), 'EA', 'EACH', 1, 100, 100, 250, 2100, 2060, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-2L') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-2L') x), 'CS6', 'CASE', 6, 310, 210, 260, 13000, 12360, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-2L') x) AND package_code = 'CS6');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x), 'EA', 'EACH', 1, 66, 66, 115, 350, 330, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x), 'IP6', 'INNER', 6, 200, 133, 117, 2150, 1980, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x) AND package_code = 'IP6');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x), 'CS24', 'CASE', 24, 400, 270, 120, 8700, 7920, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x) AND package_code = 'CS24');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x), 'PL2400', 'PALLET', 2400, 1200, 800, 1350, 895000, 792000, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x) AND package_code = 'PL2400');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-ZERO-330-CAN') x), 'EA', 'EACH', 1, 66, 66, 115, 350, 330, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-ZERO-330-CAN') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-ZERO-330-CAN') x), 'CS24', 'CASE', 24, 400, 270, 120, 8700, 7920, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-ZERO-330-CAN') x) AND package_code = 'CS24');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'ICECREAM-VANILLA-500ML') x), 'EA', 'EACH', 1, 100, 100, 95, 330, 300, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'ICECREAM-VANILLA-500ML') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'ICECREAM-VANILLA-500ML') x), 'CS8', 'CASE', 8, 410, 210, 100, 2800, 2400, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'ICECREAM-VANILLA-500ML') x) AND package_code = 'CS8');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), 'EA', 'EACH', 1, 110, 110, 125, 1450, 1350, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), 'CS6', 'CASE', 6, 340, 230, 130, 9000, 8100, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x) AND package_code = 'CS6');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x), 'EA', 'EACH', 1, 190, 190, 215, 6900, 6600, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x), 'PL96', 'PALLET', 96, 1200, 800, 1000, 690000, 633600, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x) AND package_code = 'PL96');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLEANER-500ML') x), 'EA', 'EACH', 1, 80, 50, 240, 560, 520, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLEANER-500ML') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLEANER-500ML') x), 'CS12', 'CASE', 12, 330, 210, 250, 7000, 6240, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLEANER-500ML') x) AND package_code = 'CS12');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLOTH-MICROFIBER-3PK') x), 'EA', 'EACH', 1, 200, 150, 20, 140, 120, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLOTH-MICROFIBER-3PK') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLOTH-MICROFIBER-3PK') x), 'CS24', 'CASE', 24, 410, 310, 130, 3700, 2880, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLOTH-MICROFIBER-3PK') x) AND package_code = 'CS24');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x), 'EA', 'EACH', 1, 150, 80, 30, 260, 210, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x), 'CS10', 'CASE', 10, 320, 170, 170, 2900, 2100, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x) AND package_code = 'CS10');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x), 'EA', 'EACH', 1, 300, 220, 260, 1500, 1240, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-MOVE-IN') x), 'EA', 'EACH', 1, 420, 320, 280, 4900, 3940, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-MOVE-IN') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-CHERRY-330-CAN') x), 'EA', 'EACH', 1, 66, 66, 115, 350, 330, 'DRAFT', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-CHERRY-330-CAN') x) AND package_code = 'EA');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'MILK-WHOLE-1L' AND p.package_code = 'EA') x), '614141001019', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141001019');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'MILK-WHOLE-1L' AND p.package_code = 'CS12') x), '10614141001016', 'GTIN14', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '10614141001016');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'MILK-WHOLE-2L' AND p.package_code = 'EA') x), '614141001026', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141001026');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'MILK-WHOLE-2L' AND p.package_code = 'CS6') x), '10614141001023', 'GTIN14', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '10614141001023');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'COLA-330-CAN' AND p.package_code = 'EA') x), '614141002016', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141002016');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'COLA-330-CAN' AND p.package_code = 'CS24') x), '10614141002013', 'GTIN14', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '10614141002013');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'COLA-ZERO-330-CAN' AND p.package_code = 'EA') x), '614141002023', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141002023');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'COLA-ZERO-330-CAN' AND p.package_code = 'CS24') x), '10614141002020', 'GTIN14', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '10614141002020');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'ICECREAM-VANILLA-500ML' AND p.package_code = 'EA') x), '614141003013', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141003013');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'ICECREAM-VANILLA-500ML' AND p.package_code = 'CS8') x), '10614141003010', 'GTIN14', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '10614141003010');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'PAINT-WHITE-1L' AND p.package_code = 'EA') x), '614141004010', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141004010');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'PAINT-WHITE-1L' AND p.package_code = 'CS6') x), '10614141004017', 'GTIN14', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '10614141004017');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'PAINT-WHITE-5L' AND p.package_code = 'EA') x), '614141004027', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141004027');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'CLEANER-500ML' AND p.package_code = 'EA') x), '614141005017', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141005017');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'CLEANER-500ML' AND p.package_code = 'CS12') x), '10614141005014', 'GTIN14', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '10614141005014');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'CLOTH-MICROFIBER-3PK' AND p.package_code = 'EA') x), '614141005024', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141005024');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'CLOTH-MICROFIBER-3PK' AND p.package_code = 'CS24') x), '10614141005021', 'GTIN14', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '10614141005021');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'POWERBANK-10K' AND p.package_code = 'EA') x), '614141006014', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141006014');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'POWERBANK-10K' AND p.package_code = 'CS10') x), '10614141006011', 'GTIN14', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '10614141006011');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'KIT-SPRING-CLEAN' AND p.package_code = 'EA') x), '614141007011', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141007011');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'KIT-MOVE-IN' AND p.package_code = 'EA') x), '614141007028', 'GTIN12', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '614141007028');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'COLA-330-CAN' AND p.package_code = 'IP6') x), '50614141002011', 'GTIN14', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '50614141002011');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'PAINT-WHITE-1L' AND p.package_code = 'EA') x), '4006141414016', 'GTIN13', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '4006141414016');
INSERT INTO `item_variant_attribute` (tenant_id, item_id, attribute_code, attribute_value, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x), 'SIZE', '1 L', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_variant_attribute` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x) AND attribute_code = 'SIZE');
INSERT INTO `item_variant_attribute` (tenant_id, item_id, attribute_code, attribute_value, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-2L') x), 'SIZE', '2 L', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_variant_attribute` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-2L') x) AND attribute_code = 'SIZE');
INSERT INTO `item_variant_attribute` (tenant_id, item_id, attribute_code, attribute_value, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x), 'FLAVOR', 'Original', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_variant_attribute` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x) AND attribute_code = 'FLAVOR');
INSERT INTO `item_variant_attribute` (tenant_id, item_id, attribute_code, attribute_value, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-ZERO-330-CAN') x), 'FLAVOR', 'Zero sugar', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_variant_attribute` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-ZERO-330-CAN') x) AND attribute_code = 'FLAVOR');
INSERT INTO `item_variant_attribute` (tenant_id, item_id, attribute_code, attribute_value, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), 'COLOR', 'White', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_variant_attribute` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x) AND attribute_code = 'COLOR');
INSERT INTO `item_variant_attribute` (tenant_id, item_id, attribute_code, attribute_value, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), 'SIZE', '1 L', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_variant_attribute` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x) AND attribute_code = 'SIZE');
INSERT INTO `item_variant_attribute` (tenant_id, item_id, attribute_code, attribute_value, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x), 'COLOR', 'White', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_variant_attribute` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x) AND attribute_code = 'COLOR');
INSERT INTO `item_variant_attribute` (tenant_id, item_id, attribute_code, attribute_value, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x), 'SIZE', '5 L', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_variant_attribute` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x) AND attribute_code = 'SIZE');
INSERT INTO `item_substitution` (tenant_id, item_id, substitute_item_id, priority, quantity_ratio, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-ZERO-330-CAN') x), 1, 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_substitution` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x) AND substitute_item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-ZERO-330-CAN') x));
INSERT INTO `item_substitution` (tenant_id, item_id, substitute_item_id, priority, quantity_ratio, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-2L') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x), 1, 2, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_substitution` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-2L') x) AND substitute_item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x));
INSERT INTO `item_substitution` (tenant_id, item_id, substitute_item_id, priority, quantity_ratio, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), 1, 5, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_substitution` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x) AND substitute_item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x));
INSERT INTO `kit_component` (tenant_id, kit_item_id, component_item_id, quantity, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLEANER-500ML') x), 2, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `kit_component` WHERE tenant_id = @t AND kit_item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x) AND component_item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLEANER-500ML') x));
INSERT INTO `kit_component` (tenant_id, kit_item_id, component_item_id, quantity, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLOTH-MICROFIBER-3PK') x), 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `kit_component` WHERE tenant_id = @t AND kit_item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x) AND component_item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLOTH-MICROFIBER-3PK') x));
INSERT INTO `kit_component` (tenant_id, kit_item_id, component_item_id, quantity, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-MOVE-IN') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x), 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `kit_component` WHERE tenant_id = @t AND kit_item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-MOVE-IN') x) AND component_item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x));
INSERT INTO `kit_component` (tenant_id, kit_item_id, component_item_id, quantity, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-MOVE-IN') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), 2, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `kit_component` WHERE tenant_id = @t AND kit_item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-MOVE-IN') x) AND component_item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x));
INSERT INTO `item_facility_profile` (tenant_id, item_id, facility_ref, inventory_owner_ref, min_pick_quantity, max_pick_quantity, preferred_pick_uom_ref, storage_class, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x), 'DC-CHI', 'ACME-US', 1, 720, 'EA', 'CHILLED', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_facility_profile` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x) AND facility_ref = 'DC-CHI' AND inventory_owner_ref = 'ACME-US');
INSERT INTO `item_facility_profile` (tenant_id, item_id, facility_ref, inventory_owner_ref, min_pick_quantity, max_pick_quantity, preferred_pick_uom_ref, storage_class, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x), 'STORE-CHI-001', 'ACME-US', 1, 48, 'EA', 'CHILLED', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_facility_profile` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x) AND facility_ref = 'STORE-CHI-001' AND inventory_owner_ref = 'ACME-US');
INSERT INTO `item_facility_profile` (tenant_id, item_id, facility_ref, inventory_owner_ref, min_pick_quantity, max_pick_quantity, preferred_pick_uom_ref, storage_class, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x), 'DC-CHI', 'ACME-US', 6, 2400, 'EA', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_facility_profile` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x) AND facility_ref = 'DC-CHI' AND inventory_owner_ref = 'ACME-US');
INSERT INTO `item_facility_profile` (tenant_id, item_id, facility_ref, inventory_owner_ref, min_pick_quantity, max_pick_quantity, preferred_pick_uom_ref, storage_class, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'ICECREAM-VANILLA-500ML') x), 'DC-NJ', 'ACME-US', 1, 800, 'EA', 'FROZEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_facility_profile` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'ICECREAM-VANILLA-500ML') x) AND facility_ref = 'DC-NJ' AND inventory_owner_ref = 'ACME-US');
INSERT INTO `item_facility_profile` (tenant_id, item_id, facility_ref, inventory_owner_ref, min_pick_quantity, max_pick_quantity, preferred_pick_uom_ref, storage_class, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), 'DC-FRA', 'ACME-DE', 1, 600, 'EA', 'HAZMAT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_facility_profile` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x) AND facility_ref = 'DC-FRA' AND inventory_owner_ref = 'ACME-DE');
INSERT INTO `item_facility_profile` (tenant_id, item_id, facility_ref, inventory_owner_ref, min_pick_quantity, max_pick_quantity, preferred_pick_uom_ref, storage_class, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), 'DC-NJ', 'ACME-US', 1, 600, 'EA', 'HAZMAT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_facility_profile` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x) AND facility_ref = 'DC-NJ' AND inventory_owner_ref = 'ACME-US');
INSERT INTO `item_facility_profile` (tenant_id, item_id, facility_ref, inventory_owner_ref, min_pick_quantity, max_pick_quantity, preferred_pick_uom_ref, storage_class, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x), 'FC-LAX', 'ACME-US', 1, 50, 'EA', 'HIGH_VALUE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_facility_profile` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x) AND facility_ref = 'FC-LAX' AND inventory_owner_ref = 'ACME-US');
INSERT INTO `item_facility_profile` (tenant_id, item_id, facility_ref, inventory_owner_ref, min_pick_quantity, max_pick_quantity, preferred_pick_uom_ref, storage_class, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x), 'FC-LAX', 'ACME-US', 1, 100, 'EA', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_facility_profile` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x) AND facility_ref = 'FC-LAX' AND inventory_owner_ref = 'ACME-US');
INSERT INTO `item_document` (tenant_id, item_id, document_type, object_key, sha256, expires_on, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), 'SDS', 'items/PAINT-WHITE-1L/sds-2026-01.pdf', UNHEX('5a7262f41d522d189500f40b42d9887c1b0410797ac1d6a872ff1bc6b1414aff'), '2027-06-30', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_document` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x) AND object_key = 'items/PAINT-WHITE-1L/sds-2026-01.pdf');
INSERT INTO `item_document` (tenant_id, item_id, document_type, object_key, sha256, expires_on, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x), 'SDS', 'items/PAINT-WHITE-5L/sds-2025-02.pdf', UNHEX('142722b4d22f64df82cdff81c46569f559f0bb97c8de22932386921db0191f06'), '2027-01-15', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_document` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x) AND object_key = 'items/PAINT-WHITE-5L/sds-2025-02.pdf');
INSERT INTO `item_document` (tenant_id, item_id, document_type, object_key, sha256, expires_on, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x), 'SDS', 'items/POWERBANK-10K/sds-un38-3.pdf', UNHEX('a5a55d8c68144ee8dfd734cebaf827fc2abf5d1105f8b4cdd935115204ea5da7'), '2028-03-31', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_document` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x) AND object_key = 'items/POWERBANK-10K/sds-un38-3.pdf');
INSERT INTO `item_document` (tenant_id, item_id, document_type, object_key, sha256, expires_on, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x), 'CERT_OF_ORIGIN', 'items/POWERBANK-10K/coo-cn-2026.pdf', UNHEX('74d6a93dedd9d307fcb77529ac229471473bf32d72e67f5806b970d5ae4ff3d0'), '2026-12-31', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_document` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x) AND object_key = 'items/POWERBANK-10K/coo-cn-2026.pdf');
INSERT INTO `item_trade_classification` (tenant_id, item_id, country_code, tariff_code, origin_country_code, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x), 'US', '2202100000', 'US', '2026-01-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_trade_classification` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x) AND country_code = 'US' AND valid_from = '2026-01-01');
INSERT INTO `item_trade_classification` (tenant_id, item_id, country_code, tariff_code, origin_country_code, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), 'US', '3208100000', 'DE', '2026-01-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_trade_classification` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x) AND country_code = 'US' AND valid_from = '2026-01-01');
INSERT INTO `item_trade_classification` (tenant_id, item_id, country_code, tariff_code, origin_country_code, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), 'DE', '32081090', 'DE', '2026-01-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_trade_classification` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x) AND country_code = 'DE' AND valid_from = '2026-01-01');
INSERT INTO `item_trade_classification` (tenant_id, item_id, country_code, tariff_code, origin_country_code, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x), 'US', '8507600010', 'CN', '2025-01-01', '2026-01-01', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_trade_classification` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x) AND country_code = 'US' AND valid_from = '2025-01-01');
INSERT INTO `item_trade_classification` (tenant_id, item_id, country_code, tariff_code, origin_country_code, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x), 'US', '8507600020', 'CN', '2026-01-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_trade_classification` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x) AND country_code = 'US' AND valid_from = '2026-01-01');
INSERT INTO `assortment` (tenant_id, code, name, description, channel_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, 'STORE-CORE-2026', 'Store core range 2026', 'Everyday range of all US stores', 'STORES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026');
INSERT INTO `assortment` (tenant_id, code, name, description, channel_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, 'ECOM-HOME', 'Online home range', NULL, 'ECOMMERCE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment` WHERE tenant_id = @t AND code = 'ECOM-HOME');
INSERT INTO `assortment` (tenant_id, code, name, description, channel_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, 'SUMMER-2027', 'Summer 2027 stores', 'Seasonal listing', 'STORES', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment` WHERE tenant_id = @t AND code = 'SUMMER-2027');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x), '2026-01-01', '2027-01-01', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-1L') x) AND valid_from = '2026-01-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-2L') x), '2026-01-01', '2027-01-01', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'MILK-WHOLE-2L') x) AND valid_from = '2026-01-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x), '2026-01-01', '2027-01-01', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x) AND valid_from = '2026-01-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-ZERO-330-CAN') x), '2026-01-01', '2027-01-01', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-ZERO-330-CAN') x) AND valid_from = '2026-01-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLEANER-500ML') x), '2026-01-01', '2027-01-01', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLEANER-500ML') x) AND valid_from = '2026-01-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLOTH-MICROFIBER-3PK') x), '2026-01-01', '2027-01-01', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'CLOTH-MICROFIBER-3PK') x) AND valid_from = '2026-01-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), '2026-01-01', '2027-01-01', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'STORE-CORE-2026') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x) AND valid_from = '2026-01-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'ECOM-HOME') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x), '2026-03-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'ECOM-HOME') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-1L') x) AND valid_from = '2026-03-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'ECOM-HOME') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x), '2026-03-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'ECOM-HOME') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'PAINT-WHITE-5L') x) AND valid_from = '2026-03-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'ECOM-HOME') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x), '2026-03-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'ECOM-HOME') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'POWERBANK-10K') x) AND valid_from = '2026-03-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'ECOM-HOME') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x), '2026-03-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'ECOM-HOME') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-SPRING-CLEAN') x) AND valid_from = '2026-03-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'ECOM-HOME') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-MOVE-IN') x), '2026-03-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'ECOM-HOME') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'KIT-MOVE-IN') x) AND valid_from = '2026-03-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'SUMMER-2027') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'ICECREAM-VANILLA-500ML') x), '2027-05-01', '2027-09-01', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'SUMMER-2027') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'ICECREAM-VANILLA-500ML') x) AND valid_from = '2027-05-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'SUMMER-2027') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x), '2027-05-01', '2027-09-01', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'SUMMER-2027') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'COLA-330-CAN') x) AND valid_from = '2027-05-01');

-- ======================================================================== GLOBEX
SET @t = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f';
-- profiles from the platform template (what TemplateProvisioner would copy)
INSERT INTO `handling_profile` (tenant_id, code, name, description, fragile, stackable, max_stack_count, requires_orientation, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, s.fragile, s.stackable, s.max_stack_count, s.requires_orientation, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `handling_profile` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `handling_profile` x WHERE x.tenant_id = @t AND x.code = s.code);
INSERT INTO `temperature_profile` (tenant_id, code, name, description, minimum_c, maximum_c, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, s.minimum_c, s.maximum_c, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `temperature_profile` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `temperature_profile` x WHERE x.tenant_id = @t AND x.code = s.code);
INSERT INTO `hazmat_profile` (tenant_id, code, name, description, un_number, hazard_class, packing_group, safety_document_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, s.un_number, s.hazard_class, s.packing_group, s.safety_document_ref, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `hazmat_profile` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `hazmat_profile` x WHERE x.tenant_id = @t AND x.code = s.code);
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'INDUSTRIAL', 'Industrial supplies', NULL, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'INDUSTRIAL');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'FASTENERS', 'Fasteners', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'INDUSTRIAL') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'FASTENERS');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'BOLTS', 'Bolts', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'FASTENERS') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'BOLTS');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'LUBRICANTS', 'Lubricants', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'INDUSTRIAL') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'LUBRICANTS');
INSERT INTO `merchandise_category` (tenant_id, code, name, description, parent_id, lifecycle_status, created_by, updated_by)
  SELECT @t, 'GREASES', 'Greases', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'LUBRICANTS') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `merchandise_category` WHERE tenant_id = @t AND code = 'GREASES');
INSERT INTO `brand` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @t, 'GLX_PRO', 'Globex Pro', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `brand` WHERE tenant_id = @t AND code = 'GLX_PRO');
INSERT INTO `product` (tenant_id, code, name, description, category_id, brand_id, product_type, lifecycle_status, created_by, updated_by)
  SELECT @t, 'BOLT-HEX-M8', 'Hex bolt M8, zinc plated', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'BOLTS') x), (SELECT id FROM (SELECT id FROM `brand` WHERE tenant_id = @t AND code = 'GLX_PRO') x), 'INDUSTRIAL', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE tenant_id = @t AND code = 'BOLT-HEX-M8');
INSERT INTO `product` (tenant_id, code, name, description, category_id, brand_id, product_type, lifecycle_status, created_by, updated_by)
  SELECT @t, 'GREASE-LITHIUM', 'Lithium grease', NULL, (SELECT id FROM (SELECT id FROM `merchandise_category` WHERE tenant_id = @t AND code = 'GREASES') x), (SELECT id FROM (SELECT id FROM `brand` WHERE tenant_id = @t AND code = 'GLX_PRO') x), 'INDUSTRIAL', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `product` WHERE tenant_id = @t AND code = 'GREASE-LITHIUM');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'BOLT-M8X40-ZN', 'Hex bolt M8 x 40 mm, zinc', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'BOLT-HEX-M8') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'HEAVY') x), NULL, NULL, TRUE, FALSE, FALSE, NULL, NULL, 'FIFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN');
INSERT INTO `item` (tenant_id, code, name, description, product_id, base_uom_ref, handling_profile_id, temperature_profile_id, hazmat_profile_id, lot_controlled, serial_controlled, catch_weight, shelf_life_days, min_remaining_days, rotation_method, lifecycle_status, created_by, updated_by)
  SELECT @t, 'GREASE-LI-400G', 'Lithium grease cartridge 400 g', NULL, (SELECT id FROM (SELECT id FROM `product` WHERE tenant_id = @t AND code = 'GREASE-LITHIUM') x), 'EA', (SELECT id FROM (SELECT id FROM `handling_profile` WHERE tenant_id = @t AND code = 'STANDARD') x), NULL, NULL, TRUE, FALSE, FALSE, 1825, 365, 'FIFO', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item` WHERE tenant_id = @t AND code = 'GREASE-LI-400G');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x), 'EA', 'EACH', 1, 13, 13, 46, 22, 22, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x), 'BX100', 'INNER', 100, 160, 110, 60, 2300, 2200, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x) AND package_code = 'BX100');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x), 'CS2000', 'CASE', 2000, 400, 300, 200, 47000, 44000, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x) AND package_code = 'CS2000');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'GREASE-LI-400G') x), 'EA', 'EACH', 1, 55, 55, 235, 460, 400, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'GREASE-LI-400G') x) AND package_code = 'EA');
INSERT INTO `item_packaging` (tenant_id, item_id, package_code, package_level, base_quantity, length_mm, width_mm, height_mm, gross_weight_g, net_weight_g, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'GREASE-LI-400G') x), 'CS24', 'CASE', 24, 340, 230, 250, 11500, 9600, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_packaging` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'GREASE-LI-400G') x) AND package_code = 'CS24');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'BOLT-M8X40-ZN' AND p.package_code = 'BX100') x), '5061234500013', 'GTIN13', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '5061234500013');
INSERT INTO `item_barcode` (tenant_id, packaging_id, barcode, symbology, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT p.id FROM `item_packaging` p JOIN `item` i ON i.id = p.item_id WHERE p.tenant_id = @t AND i.code = 'GREASE-LI-400G' AND p.package_code = 'EA') x), '5061234500020', 'GTIN13', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_barcode` WHERE tenant_id = @t AND barcode = '5061234500020');
INSERT INTO `item_facility_profile` (tenant_id, item_id, facility_ref, inventory_owner_ref, min_pick_quantity, max_pick_quantity, preferred_pick_uom_ref, storage_class, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x), 'DC-MAN', 'GLX-UK', 100, 20000, 'EA', 'BULK', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_facility_profile` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x) AND facility_ref = 'DC-MAN' AND inventory_owner_ref = 'GLX-UK');
INSERT INTO `item_facility_profile` (tenant_id, item_id, facility_ref, inventory_owner_ref, min_pick_quantity, max_pick_quantity, preferred_pick_uom_ref, storage_class, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'GREASE-LI-400G') x), 'DC-MAN', 'GLX-UK', 1, 480, 'EA', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_facility_profile` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'GREASE-LI-400G') x) AND facility_ref = 'DC-MAN' AND inventory_owner_ref = 'GLX-UK');
INSERT INTO `item_trade_classification` (tenant_id, item_id, country_code, tariff_code, origin_country_code, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x), 'GB', '7318158100', 'GB', '2026-01-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `item_trade_classification` WHERE tenant_id = @t AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x) AND country_code = 'GB' AND valid_from = '2026-01-01');
INSERT INTO `assortment` (tenant_id, code, name, description, channel_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, 'WHOLESALE-UK', 'UK trade counter range', NULL, 'WHOLESALE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment` WHERE tenant_id = @t AND code = 'WHOLESALE-UK');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'WHOLESALE-UK') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x), '2026-01-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'WHOLESALE-UK') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'BOLT-M8X40-ZN') x) AND valid_from = '2026-01-01');
INSERT INTO `assortment_item` (tenant_id, assortment_id, item_id, valid_from, valid_to, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'WHOLESALE-UK') x), (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'GREASE-LI-400G') x), '2026-01-01', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `assortment_item` WHERE tenant_id = @t AND assortment_id = (SELECT id FROM (SELECT id FROM `assortment` WHERE tenant_id = @t AND code = 'WHOLESALE-UK') x) AND item_id = (SELECT id FROM (SELECT id FROM `item` WHERE tenant_id = @t AND code = 'GREASE-LI-400G') x) AND valid_from = '2026-01-01');
