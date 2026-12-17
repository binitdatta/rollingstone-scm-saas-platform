-- Local profile only (db/seed-dev). Re-runnable: every insert skips rows that already exist, so edits made through
-- the API survive a re-run. Seeded rows have no history/outbox events: they stand for data that existed before this
-- service. Codes owned by other services match their demo data: facilities from enterprise-service (DC-CHI, DC-NJ,
-- DC-MAN), business calendars from reference-data-service (US-WAREHOUSE-6D, US-FEDERAL), temperature and handling
-- profiles from item-service (AMBIENT, CHILLED; FRAGILE, HEAVY). Generated: keep it in step with the business rules
-- (pickable location types on pick paths, volume within dimensions ...).
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME', 'ACTIVE', 0),
  ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX', 'ACTIVE', 0);

-- ======================================================================== ACME
SET @t = '7c9e6679-7425-40de-944b-e07fc1f90ae7';
INSERT INTO `zone_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `zone_type` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `zone_type` x WHERE x.tenant_id = @t AND x.code = s.code);
INSERT INTO `location_type` (tenant_id, code, name, description, pickable, reservable, mixed_item_allowed, mixed_lot_allowed, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, s.pickable, s.reservable, s.mixed_item_allowed, s.mixed_lot_allowed, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `location_type` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `location_type` x WHERE x.tenant_id = @t AND x.code = s.code);
INSERT INTO `equipment_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `equipment_type` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `equipment_type` x WHERE x.tenant_id = @t AND x.code = s.code);
-- ---------------------------------------------------------------- WH-CHI: Chicago DC, fully configured
INSERT INTO `warehouse` (tenant_id, code, name, description, facility_ref, calendar_ref, time_zone, lifecycle_status, created_by, updated_by)
  SELECT @t, 'WH-CHI', 'Chicago DC', 'Main US distribution center: ambient and chilled, e-commerce and store replenishment', 'DC-CHI', 'US-WAREHOUSE-6D', 'America/Chicago', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `warehouse` WHERE tenant_id = @t AND code = 'WH-CHI');
SET @wh = (SELECT id FROM `warehouse` WHERE tenant_id = @t AND code = 'WH-CHI');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'RECEIVING') x), 'RCV', 'Receiving', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'RESERVE') x), 'RES-A', 'Ambient reserve', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'FORWARD_PICK') x), 'PICK-A', 'Ambient pick', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'RESERVE') x), 'COLD-1', 'Chilled storage', 'CHILLED', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'COLD-1');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'PACKING') x), 'PACK', 'Pack hall', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PACK');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'STAGING') x), 'STG-OUT', 'Outbound staging', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'STG-OUT');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'QUARANTINE') x), 'QA', 'Quality hold', NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'QA');
INSERT INTO `aisle` (tenant_id, zone_id, code, traversal_order, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x), 'A01', 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01');
INSERT INTO `aisle` (tenant_id, zone_id, code, traversal_order, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x), 'A02', 2, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A02');
INSERT INTO `aisle` (tenant_id, zone_id, code, traversal_order, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x), 'R01', 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x) AND code = 'R01');
INSERT INTO `rack` (tenant_id, aisle_id, code, rack_type, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01') x), 'R01', 'CARTON_FLOW', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01') x) AND code = 'R01');
INSERT INTO `rack` (tenant_id, aisle_id, code, rack_type, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A02') x), 'R01', 'SHELVING', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A02') x) AND code = 'R01');
INSERT INTO `rack` (tenant_id, aisle_id, code, rack_type, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x) AND code = 'R01') x), 'R01', 'SELECTIVE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x) AND code = 'R01') x) AND code = 'R01');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x), (SELECT id FROM (SELECT id FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01') x) AND code = 'R01') x), (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'CARTON_FLOW') x), 'A01-01-A', '01', 'A', NULL, 'WH-CHI-PICK-A-A01-01-A', 10, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01-01-A');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x), (SELECT id FROM (SELECT id FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01') x) AND code = 'R01') x), (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'CARTON_FLOW') x), 'A01-02-A', '02', 'A', NULL, 'WH-CHI-PICK-A-A01-02-A', 20, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01-02-A');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x), (SELECT id FROM (SELECT id FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A02') x) AND code = 'R01') x), (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'SHELF_BIN') x), 'A02-01-A', '01', 'A', '1', 'WH-CHI-PICK-A-A02-01-A', 30, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A02-01-A');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x), (SELECT id FROM (SELECT id FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A02') x) AND code = 'R01') x), (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'SHELF_BIN') x), 'A02-02-A', '02', 'A', '1', 'WH-CHI-PICK-A-A02-02-A', 40, 'BLOCKED', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A02-02-A');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x), (SELECT id FROM (SELECT id FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x) AND code = 'R01') x) AND code = 'R01') x), (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'PALLET_RACK') x), 'R01-01-1', '01', '1', NULL, 'WH-CHI-RES-A-R01-01-1', 0, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x) AND code = 'R01-01-1');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x), (SELECT id FROM (SELECT id FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x) AND code = 'R01') x) AND code = 'R01') x), (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'PALLET_RACK') x), 'R01-01-2', '01', '2', NULL, 'WH-CHI-RES-A-R01-01-2', 0, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x) AND code = 'R01-01-2');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'COLD-1') x), NULL, (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'BULK_FLOOR') x), 'C-01', NULL, NULL, NULL, 'WH-CHI-COLD-1-C-01', 0, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'COLD-1') x) AND code = 'C-01');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV') x), NULL, (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'DOCK_STAGING') x), 'RCV-01', NULL, NULL, NULL, 'WH-CHI-RCV-RCV-01', 0, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV') x) AND code = 'RCV-01');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'STG-OUT') x), NULL, (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'DOCK_STAGING') x), 'STG-01', NULL, NULL, NULL, 'WH-CHI-STG-OUT-STG-01', 0, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'STG-OUT') x) AND code = 'STG-01');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'QA') x), NULL, (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'QUARANTINE') x), 'QA-01', NULL, NULL, NULL, 'WH-CHI-QA-QA-01', 0, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'QA') x) AND code = 'QA-01');
INSERT INTO `location_capacity` (tenant_id, location_id, max_weight_kg, max_volume_m3, max_pallets, length_mm, width_mm, height_mm, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01-01-A') x), 250, 0.8, NULL, 1200, 900, 800, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location_capacity` WHERE tenant_id = @t AND location_id = (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01-01-A') x));
INSERT INTO `location_capacity` (tenant_id, location_id, max_weight_kg, max_volume_m3, max_pallets, length_mm, width_mm, height_mm, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01-02-A') x), 250, 0.8, NULL, 1200, 900, 800, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location_capacity` WHERE tenant_id = @t AND location_id = (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01-02-A') x));
INSERT INTO `location_capacity` (tenant_id, location_id, max_weight_kg, max_volume_m3, max_pallets, length_mm, width_mm, height_mm, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A02-01-A') x), 40, 0.1, NULL, 600, 400, 400, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location_capacity` WHERE tenant_id = @t AND location_id = (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A02-01-A') x));
INSERT INTO `location_capacity` (tenant_id, location_id, max_weight_kg, max_volume_m3, max_pallets, length_mm, width_mm, height_mm, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x) AND code = 'R01-01-1') x), 1000, 1.728, 1, 1200, 1000, 1500, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location_capacity` WHERE tenant_id = @t AND location_id = (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x) AND code = 'R01-01-1') x));
INSERT INTO `location_capacity` (tenant_id, location_id, max_weight_kg, max_volume_m3, max_pallets, length_mm, width_mm, height_mm, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x) AND code = 'R01-01-2') x), 1000, 1.728, 1, 1200, 1000, 1500, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location_capacity` WHERE tenant_id = @t AND location_id = (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A') x) AND code = 'R01-01-2') x));
INSERT INTO `location_capacity` (tenant_id, location_id, max_weight_kg, max_volume_m3, max_pallets, length_mm, width_mm, height_mm, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'COLD-1') x) AND code = 'C-01') x), 4000, NULL, 4, NULL, NULL, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location_capacity` WHERE tenant_id = @t AND location_id = (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'COLD-1') x) AND code = 'C-01') x));
INSERT INTO `storage_compatibility` (tenant_id, warehouse_id, location_type_id, handling_class, allowed, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'BULK_FLOOR') x), 'FRAGILE', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `storage_compatibility` WHERE tenant_id = @t AND warehouse_id = @wh AND location_type_id = (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'BULK_FLOOR') x) AND handling_class = 'FRAGILE');
INSERT INTO `storage_compatibility` (tenant_id, warehouse_id, location_type_id, handling_class, allowed, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'SHELF_BIN') x), 'HEAVY', FALSE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `storage_compatibility` WHERE tenant_id = @t AND warehouse_id = @wh AND location_type_id = (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'SHELF_BIN') x) AND handling_class = 'HEAVY');
INSERT INTO `storage_compatibility` (tenant_id, warehouse_id, location_type_id, handling_class, allowed, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'SHELF_BIN') x), 'FRAGILE', TRUE, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `storage_compatibility` WHERE tenant_id = @t AND warehouse_id = @wh AND location_type_id = (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'SHELF_BIN') x) AND handling_class = 'FRAGILE');
INSERT INTO `dock_door` (tenant_id, warehouse_id, code, direction, staging_zone_id, max_trailer_length_m, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'D01', 'INBOUND', (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV') x), 16.15, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `dock_door` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'D01');
INSERT INTO `dock_door` (tenant_id, warehouse_id, code, direction, staging_zone_id, max_trailer_length_m, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'D02', 'OUTBOUND', (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'STG-OUT') x), 16.15, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `dock_door` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'D02');
INSERT INTO `dock_door` (tenant_id, warehouse_id, code, direction, staging_zone_id, max_trailer_length_m, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'D03', 'BOTH', NULL, 13.6, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `dock_door` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'D03');
INSERT INTO `yard_position` (tenant_id, warehouse_id, code, position_type, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'G1', 'GATE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `yard_position` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'G1');
INSERT INTO `yard_position` (tenant_id, warehouse_id, code, position_type, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'P-001', 'PARKING', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `yard_position` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'P-001');
INSERT INTO `yard_position` (tenant_id, warehouse_id, code, position_type, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'P-002', 'PARKING', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `yard_position` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'P-002');
INSERT INTO `yard_position` (tenant_id, warehouse_id, code, position_type, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'H-01', 'HOLD', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `yard_position` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'H-01');
INSERT INTO `equipment` (tenant_id, warehouse_id, equipment_type_id, code, serial_number, max_load_kg, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `equipment_type` WHERE tenant_id = @t AND code = 'REACH_TRUCK') x), 'RT-01', 'RTX-4471-CHI', 1600, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `equipment` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RT-01');
INSERT INTO `equipment` (tenant_id, warehouse_id, equipment_type_id, code, serial_number, max_load_kg, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `equipment_type` WHERE tenant_id = @t AND code = 'PALLET_JACK') x), 'PJ-01', 'PJ-22018', 2000, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `equipment` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PJ-01');
INSERT INTO `equipment` (tenant_id, warehouse_id, equipment_type_id, code, serial_number, max_load_kg, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `equipment_type` WHERE tenant_id = @t AND code = 'ORDER_PICKER') x), 'OP-01', 'OPK-90311', 1000, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `equipment` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'OP-01');
INSERT INTO `equipment` (tenant_id, warehouse_id, equipment_type_id, code, serial_number, max_load_kg, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `equipment_type` WHERE tenant_id = @t AND code = 'CONVEYOR') x), 'CV-01', NULL, NULL, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `equipment` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'CV-01');
INSERT INTO `work_area` (tenant_id, warehouse_id, code, name, operation_type, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'RCV-1', 'Receiving team', 'RECEIVING', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV-1');
INSERT INTO `work_area_zone` (tenant_id, work_area_id, zone_id, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV-1') x), (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `work_area_zone` WHERE tenant_id = @t AND work_area_id = (SELECT id FROM (SELECT id FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV-1') x) AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV') x));
INSERT INTO `work_area` (tenant_id, warehouse_id, code, name, operation_type, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'PICK-AMB', 'Ambient pickers', 'PICKING', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-AMB');
INSERT INTO `work_area_zone` (tenant_id, work_area_id, zone_id, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-AMB') x), (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `work_area_zone` WHERE tenant_id = @t AND work_area_id = (SELECT id FROM (SELECT id FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-AMB') x) AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x));
INSERT INTO `work_area` (tenant_id, warehouse_id, code, name, operation_type, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'PACK-1', 'Pack hall', 'PACKING', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PACK-1');
INSERT INTO `work_area_zone` (tenant_id, work_area_id, zone_id, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PACK-1') x), (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PACK') x), 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `work_area_zone` WHERE tenant_id = @t AND work_area_id = (SELECT id FROM (SELECT id FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PACK-1') x) AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PACK') x));
INSERT INTO `packing_station` (tenant_id, work_area_id, code, station_type, max_weight_kg, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PACK-1') x), 'PK-01', 'SINGLES', 30, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `packing_station` WHERE tenant_id = @t AND work_area_id = (SELECT id FROM (SELECT id FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PACK-1') x) AND code = 'PK-01');
INSERT INTO `packing_station` (tenant_id, work_area_id, code, station_type, max_weight_kg, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PACK-1') x), 'PK-02', 'MULTI_ITEM', 50, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `packing_station` WHERE tenant_id = @t AND work_area_id = (SELECT id FROM (SELECT id FROM `work_area` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PACK-1') x) AND code = 'PK-02');
INSERT INTO `pick_path` (tenant_id, warehouse_id, code, strategy, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'AMB-MAIN', 'SEQUENCE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'AMB-MAIN');
INSERT INTO `pick_path_step` (tenant_id, pick_path_id, location_id, sequence_no, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'AMB-MAIN') x), (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01-01-A') x), 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `pick_path_step` WHERE tenant_id = @t AND pick_path_id = (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'AMB-MAIN') x) AND sequence_no = 1);
INSERT INTO `pick_path_step` (tenant_id, pick_path_id, location_id, sequence_no, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'AMB-MAIN') x), (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A01-02-A') x), 2, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `pick_path_step` WHERE tenant_id = @t AND pick_path_id = (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'AMB-MAIN') x) AND sequence_no = 2);
INSERT INTO `pick_path_step` (tenant_id, pick_path_id, location_id, sequence_no, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'AMB-MAIN') x), (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A02-01-A') x), 3, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `pick_path_step` WHERE tenant_id = @t AND pick_path_id = (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'AMB-MAIN') x) AND sequence_no = 3);
INSERT INTO `pick_path_step` (tenant_id, pick_path_id, location_id, sequence_no, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'AMB-MAIN') x), (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'A02-02-A') x), 4, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `pick_path_step` WHERE tenant_id = @t AND pick_path_id = (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'AMB-MAIN') x) AND sequence_no = 4);
INSERT INTO `warehouse_strategy` (tenant_id, warehouse_id, strategy_type, code, priority, rules, effective_from, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'PUTAWAY', 'PUT-VELOCITY', 1, '{"method": "ZONE_BY_VELOCITY", "fastMoverZones": ["PICK-A"], "slowMoverZones": ["RES-A"]}', '2026-01-01 06:00:00.000000', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `warehouse_strategy` WHERE tenant_id = @t AND warehouse_id = @wh AND strategy_type = 'PUTAWAY' AND code = 'PUT-VELOCITY');
INSERT INTO `warehouse_strategy` (tenant_id, warehouse_id, strategy_type, code, priority, rules, effective_from, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'ALLOCATION', 'FEFO-FOOD', 1, '{"method": "FEFO", "minRemainingShelfLifeDays": 30}', '2026-01-01 06:00:00.000000', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `warehouse_strategy` WHERE tenant_id = @t AND warehouse_id = @wh AND strategy_type = 'ALLOCATION' AND code = 'FEFO-FOOD');
INSERT INTO `warehouse_strategy` (tenant_id, warehouse_id, strategy_type, code, priority, rules, effective_from, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'ALLOCATION', 'FIFO-DEFAULT', 2, '{"method": "FIFO"}', '2026-01-01 06:00:00.000000', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `warehouse_strategy` WHERE tenant_id = @t AND warehouse_id = @wh AND strategy_type = 'ALLOCATION' AND code = 'FIFO-DEFAULT');
INSERT INTO `warehouse_strategy` (tenant_id, warehouse_id, strategy_type, code, priority, rules, effective_from, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'PICKING', 'ZONE-PICK', 1, '{"method": "ZONE", "maxPickersPerZone": 4}', '2026-01-01 06:00:00.000000', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `warehouse_strategy` WHERE tenant_id = @t AND warehouse_id = @wh AND strategy_type = 'PICKING' AND code = 'ZONE-PICK');
INSERT INTO `warehouse_strategy` (tenant_id, warehouse_id, strategy_type, code, priority, rules, effective_from, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'REPLENISHMENT', 'MIN-MAX', 1, '{"method": "MIN_MAX", "triggerPercent": 25}', '2026-01-01 06:00:00.000000', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `warehouse_strategy` WHERE tenant_id = @t AND warehouse_id = @wh AND strategy_type = 'REPLENISHMENT' AND code = 'MIN-MAX');
INSERT INTO `wave_template` (tenant_id, warehouse_id, code, fulfillment_type, max_order_lines, max_orders, selection_rules, release_rules, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'ECOM-AM', 'ECOMMERCE', 600, 200, '{"orderPriority": ["EXPRESS", "STANDARD"], "maxWeightKg": 25}', '{"cutoffTime": "11:00", "autoRelease": true}', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `wave_template` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'ECOM-AM');
INSERT INTO `wave_template` (tenant_id, warehouse_id, code, fulfillment_type, max_order_lines, max_orders, selection_rules, release_rules, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'STORE-REPL', 'STORE', 2000, 20, '{"destinationTypes": ["STORE"]}', '{"cutoffTime": "16:00", "autoRelease": false}', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `wave_template` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'STORE-REPL');
INSERT INTO `label_template` (tenant_id, warehouse_id, code, label_type, template_format, template_object_key, revision, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'CARTON-STD', 'CARTON', 'ZPL', 'labels/acme/chi/carton-std-r1.zpl', 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `label_template` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'CARTON-STD' AND revision = 1);
INSERT INTO `label_template` (tenant_id, warehouse_id, code, label_type, template_format, template_object_key, revision, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'PALLET-SSCC', 'PALLET', 'ZPL', 'labels/acme/chi/pallet-sscc-r1.zpl', 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `label_template` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PALLET-SSCC' AND revision = 1);
-- ---------------------------------------------------------------- WH-NJ: Edison DC, layout only
INSERT INTO `warehouse` (tenant_id, code, name, description, facility_ref, calendar_ref, time_zone, lifecycle_status, created_by, updated_by)
  SELECT @t, 'WH-NJ', 'Edison DC', 'East coast distribution center', 'DC-NJ', 'US-FEDERAL', 'America/New_York', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `warehouse` WHERE tenant_id = @t AND code = 'WH-NJ');
SET @wh = (SELECT id FROM `warehouse` WHERE tenant_id = @t AND code = 'WH-NJ');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'RECEIVING') x), 'RCV', 'Receiving', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'RESERVE') x), 'RES-A', 'Ambient reserve', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES-A');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'FORWARD_PICK') x), 'PICK-A', 'Ambient pick', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x), NULL, (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'SHELF_BIN') x), 'P-001', NULL, NULL, NULL, 'WH-NJ-PICK-A-P-001', 10, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'P-001');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x), NULL, (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'SHELF_BIN') x), 'P-002', NULL, NULL, NULL, 'WH-NJ-PICK-A-P-002', 20, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-A') x) AND code = 'P-002');
INSERT INTO `dock_door` (tenant_id, warehouse_id, code, direction, staging_zone_id, max_trailer_length_m, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'D01', 'BOTH', (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV') x), 16.15, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `dock_door` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'D01');
-- ======================================================================== GLOBEX
SET @t = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f';
INSERT INTO `zone_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `zone_type` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `zone_type` x WHERE x.tenant_id = @t AND x.code = s.code);
INSERT INTO `location_type` (tenant_id, code, name, description, pickable, reservable, mixed_item_allowed, mixed_lot_allowed, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, s.pickable, s.reservable, s.mixed_item_allowed, s.mixed_lot_allowed, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `location_type` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `location_type` x WHERE x.tenant_id = @t AND x.code = s.code);
INSERT INTO `equipment_type` (tenant_id, code, name, description, lifecycle_status, created_by, updated_by)
  SELECT @t, s.code, s.name, s.description, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM `equipment_type` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `equipment_type` x WHERE x.tenant_id = @t AND x.code = s.code);
INSERT INTO `warehouse` (tenant_id, code, name, description, facility_ref, calendar_ref, time_zone, lifecycle_status, created_by, updated_by)
  SELECT @t, 'WH-MAN', 'Manchester DC', 'UK distribution center', 'DC-MAN', NULL, 'Europe/London', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `warehouse` WHERE tenant_id = @t AND code = 'WH-MAN');
SET @wh = (SELECT id FROM `warehouse` WHERE tenant_id = @t AND code = 'WH-MAN');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'RECEIVING') x), 'RCV', 'Goods in', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'RESERVE') x), 'RES', 'Reserve', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES');
INSERT INTO `zone` (tenant_id, warehouse_id, zone_type_id, code, name, temperature_profile_ref, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, (SELECT id FROM (SELECT id FROM `zone_type` WHERE tenant_id = @t AND code = 'FORWARD_PICK') x), 'PICK', 'Pick face', 'AMBIENT', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK');
INSERT INTO `aisle` (tenant_id, zone_id, code, traversal_order, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x), 'AA', 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x) AND code = 'AA');
INSERT INTO `rack` (tenant_id, aisle_id, code, rack_type, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x) AND code = 'AA') x), 'R1', 'SHELVING', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x) AND code = 'AA') x) AND code = 'R1');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x), (SELECT id FROM (SELECT id FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x) AND code = 'AA') x) AND code = 'R1') x), (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'SHELF_BIN') x), 'AA-01', '01', 'A', NULL, 'WH-MAN-PICK-AA-01', 10, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x) AND code = 'AA-01');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x), (SELECT id FROM (SELECT id FROM `rack` WHERE tenant_id = @t AND aisle_id = (SELECT id FROM (SELECT id FROM `aisle` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x) AND code = 'AA') x) AND code = 'R1') x), (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'SHELF_BIN') x), 'AA-02', '02', 'A', NULL, 'WH-MAN-PICK-AA-02', 20, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x) AND code = 'AA-02');
INSERT INTO `location` (tenant_id, zone_id, rack_id, location_type_id, code, bay, level_code, position_code, barcode, pick_sequence, operational_state, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES') x), NULL, (SELECT id FROM (SELECT id FROM `location_type` WHERE tenant_id = @t AND code = 'BULK_FLOOR') x), 'B-01', NULL, NULL, NULL, 'WH-MAN-RES-B-01', 0, 'OPEN', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RES') x) AND code = 'B-01');
INSERT INTO `dock_door` (tenant_id, warehouse_id, code, direction, staging_zone_id, max_trailer_length_m, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'DR1', 'INBOUND', (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'RCV') x), 13.6, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `dock_door` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'DR1');
INSERT INTO `dock_door` (tenant_id, warehouse_id, code, direction, staging_zone_id, max_trailer_length_m, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'DR2', 'OUTBOUND', NULL, 13.6, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `dock_door` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'DR2');
INSERT INTO `pick_path` (tenant_id, warehouse_id, code, strategy, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'PICK-MAIN', 'SEQUENCE', 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-MAIN');
INSERT INTO `pick_path_step` (tenant_id, pick_path_id, location_id, sequence_no, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-MAIN') x), (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x) AND code = 'AA-01') x), 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `pick_path_step` WHERE tenant_id = @t AND pick_path_id = (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-MAIN') x) AND sequence_no = 1);
INSERT INTO `pick_path_step` (tenant_id, pick_path_id, location_id, sequence_no, lifecycle_status, created_by, updated_by)
  SELECT @t, (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-MAIN') x), (SELECT id FROM (SELECT id FROM `location` WHERE tenant_id = @t AND zone_id = (SELECT id FROM (SELECT id FROM `zone` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK') x) AND code = 'AA-02') x), 2, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `pick_path_step` WHERE tenant_id = @t AND pick_path_id = (SELECT id FROM (SELECT id FROM `pick_path` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'PICK-MAIN') x) AND sequence_no = 2);
INSERT INTO `label_template` (tenant_id, warehouse_id, code, label_type, template_format, template_object_key, revision, lifecycle_status, created_by, updated_by)
  SELECT @t, @wh, 'CARTON-STD', 'CARTON', 'PDF', 'labels/globex/man/carton-std-r1.pdf', 1, 'ACTIVE', 'system:dev-seed', 'system:dev-seed' FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `label_template` WHERE tenant_id = @t AND warehouse_id = @wh AND code = 'CARTON-STD' AND revision = 1);
