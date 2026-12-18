-- Local profile only (db/seed-dev). Re-runnable: setup rows are inserted only when missing, and the opening stock only
-- once per tenant (guarded by its OPENING-BALANCE command), so stock moved through the API survives a re-run. Seeded
-- rows have no history/outbox events: they stand for data that existed before this service.
--
-- Codes owned by other services match their demo data: legal entities ACME-US, ACME-DE and GLX-UK and facilities
-- DC-CHI / DC-MAN (enterprise-service); items and their lot / serial control (item-service); location barcodes in
-- WH-CHI (facility DC-CHI) and WH-MAN (DC-MAN) (warehouse-config-service).
--
-- ACME, owner ACME-US, DC-CHI, opening stock posted as one RECEIVE transaction (TX-OPENING-ACME), 1 December 2026:
--   MILK-WHOLE-1L  lot L-MILK-2612A (exp 2027-01-10) 120 + lot L-MILK-2612B (exp 2027-01-05) 60  at WH-CHI-COLD-1-C-01
--   COLA-330-CAN   lot L-COLA-2611  480 on pallet LPN-CHI-000001 at WH-CHI-RES-A-R01-01-1, 96 at WH-CHI-PICK-A-A01-01-A,
--                  12 DAMAGED at WH-CHI-QA-QA-01
--   CLOTH-MICROFIBER-3PK 200, PAINT-WHITE-1L lot L-PAINT-2610 48, POWERBANK-10K 3 (serials PB-1001..PB-1003)
--                  at WH-CHI-PICK-A-A02-01-A (a mixed shelf bin)
--   Owner ACME-DE is a DRAFT (approve it on /ui/approvals). Pallet LPN-CHI-000002 is empty, ready for receipts.
-- GLOBEX, owner GLX-UK, DC-MAN: BOLT-M8X40-ZN lot L-BOLT-2609 1000 at WH-MAN-PICK-AA-01 (TX-OPENING-GLOBEX).
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME', 'ACTIVE', 0),
  ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX', 'ACTIVE', 0);

-- ======================================================================== ACME
SET @t = '7c9e6679-7425-40de-944b-e07fc1f90ae7';
SET @by = 'system:dev-seed';
INSERT INTO `stock_status` (tenant_id, status_code, description, allocatable, sellable, lifecycle_status, created_by, updated_by)
  SELECT @t, s.status_code, s.description, s.allocatable, s.sellable, 'ACTIVE', @by, @by FROM `stock_status` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `stock_status` x WHERE x.tenant_id = @t AND x.status_code = s.status_code);
INSERT INTO `inventory_owner` (tenant_id, owner_ref, owner_code, status, lifecycle_status, created_by, updated_by)
  SELECT @t, 'ACME-US', 'ACME-US', 'OPEN', 'ACTIVE', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `inventory_owner` WHERE tenant_id = @t AND owner_code = 'ACME-US');
INSERT INTO `inventory_owner` (tenant_id, owner_ref, owner_code, status, lifecycle_status, created_by, updated_by)
  SELECT @t, 'ACME-DE', 'ACME-DE', 'OPEN', 'DRAFT', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `inventory_owner` WHERE tenant_id = @t AND owner_code = 'ACME-DE');
SET @owner = (SELECT id FROM `inventory_owner` WHERE tenant_id = @t AND owner_code = 'ACME-US');
SET @avail = (SELECT id FROM `stock_status` WHERE tenant_id = @t AND status_code = 'AVAILABLE');
SET @damaged = (SELECT id FROM `stock_status` WHERE tenant_id = @t AND status_code = 'DAMAGED');

INSERT INTO `inventory_lot` (tenant_id, owner_id, item_ref, lot_code, manufactured_on, expires_on, origin_country, lifecycle_status, created_by, updated_by)
  SELECT @t, @owner, 'MILK-WHOLE-1L', 'L-MILK-2612A', '2026-12-15', '2027-01-10', 'US', 'ACTIVE', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `inventory_lot` WHERE tenant_id = @t AND owner_id = @owner AND item_ref = 'MILK-WHOLE-1L' AND lot_code = 'L-MILK-2612A');
INSERT INTO `inventory_lot` (tenant_id, owner_id, item_ref, lot_code, manufactured_on, expires_on, origin_country, lifecycle_status, created_by, updated_by)
  SELECT @t, @owner, 'MILK-WHOLE-1L', 'L-MILK-2612B', '2026-12-10', '2027-01-05', 'US', 'ACTIVE', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `inventory_lot` WHERE tenant_id = @t AND owner_id = @owner AND item_ref = 'MILK-WHOLE-1L' AND lot_code = 'L-MILK-2612B');
INSERT INTO `inventory_lot` (tenant_id, owner_id, item_ref, lot_code, manufactured_on, expires_on, origin_country, lifecycle_status, created_by, updated_by)
  SELECT @t, @owner, 'COLA-330-CAN', 'L-COLA-2611', '2026-11-02', '2027-07-30', 'US', 'ACTIVE', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `inventory_lot` WHERE tenant_id = @t AND owner_id = @owner AND item_ref = 'COLA-330-CAN' AND lot_code = 'L-COLA-2611');
INSERT INTO `inventory_lot` (tenant_id, owner_id, item_ref, lot_code, manufactured_on, expires_on, origin_country, lifecycle_status, created_by, updated_by)
  SELECT @t, @owner, 'PAINT-WHITE-1L', 'L-PAINT-2610', '2026-10-05', '2028-10-04', 'US', 'ACTIVE', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `inventory_lot` WHERE tenant_id = @t AND owner_id = @owner AND item_ref = 'PAINT-WHITE-1L' AND lot_code = 'L-PAINT-2610');
SET @milkA = (SELECT id FROM `inventory_lot` WHERE tenant_id = @t AND owner_id = @owner AND item_ref = 'MILK-WHOLE-1L' AND lot_code = 'L-MILK-2612A');
SET @milkB = (SELECT id FROM `inventory_lot` WHERE tenant_id = @t AND owner_id = @owner AND item_ref = 'MILK-WHOLE-1L' AND lot_code = 'L-MILK-2612B');
SET @cola = (SELECT id FROM `inventory_lot` WHERE tenant_id = @t AND owner_id = @owner AND item_ref = 'COLA-330-CAN' AND lot_code = 'L-COLA-2611');
SET @paint = (SELECT id FROM `inventory_lot` WHERE tenant_id = @t AND owner_id = @owner AND item_ref = 'PAINT-WHITE-1L' AND lot_code = 'L-PAINT-2610');

INSERT INTO `handling_unit` (tenant_id, facility_ref, owner_id, lpn, hu_type, parent_id, location_ref, status, sscc, lifecycle_status, created_by, updated_by)
  SELECT @t, 'DC-CHI', @owner, 'LPN-CHI-000001', 'PALLET', NULL, 'WH-CHI-RES-A-R01-01-1', 'OPEN', '000123450000000017', 'ACTIVE', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `handling_unit` WHERE tenant_id = @t AND facility_ref = 'DC-CHI' AND lpn = 'LPN-CHI-000001');
INSERT INTO `handling_unit` (tenant_id, facility_ref, owner_id, lpn, hu_type, parent_id, location_ref, status, sscc, lifecycle_status, created_by, updated_by)
  SELECT @t, 'DC-CHI', @owner, 'LPN-CHI-000002', 'PALLET', NULL, 'WH-CHI-RCV-RCV-01', 'EMPTY', NULL, 'ACTIVE', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `handling_unit` WHERE tenant_id = @t AND facility_ref = 'DC-CHI' AND lpn = 'LPN-CHI-000002');
SET @hu1 = (SELECT id FROM `handling_unit` WHERE tenant_id = @t AND facility_ref = 'DC-CHI' AND lpn = 'LPN-CHI-000001');

-- Opening stock: once. The balances are created with their quantity and one RECEIVE transaction with a ledger line
-- per balance (before 0, after = quantity), exactly as a receipt through the API would have left them.
SET @seeded = (SELECT COUNT(*) FROM `inventory_command` WHERE tenant_id = @t AND source_reference = 'OPENING-BALANCE');
INSERT INTO `inventory_command` (tenant_id, command_id, command_type, source_system, source_reference, request_hash, status, committed_at, lifecycle_status, created_by, updated_by)
  SELECT @t, UNHEX(MD5('acme-opening-balance')), 'RECEIVE', 'MIGRATION', 'OPENING-BALANCE', UNHEX(SHA2('acme-opening-balance', 256)), 'COMMITTED', '2026-12-01 06:00:00', 'ACTIVE', @by, @by FROM DUAL
  WHERE @seeded = 0;
SET @cmd = (SELECT id FROM `inventory_command` WHERE tenant_id = @t AND source_reference = 'OPENING-BALANCE');
INSERT INTO `inventory_transaction` (tenant_id, command_id, transaction_number, transaction_type, reason_code, occurred_at, actor_subject, reversal_of, lifecycle_status, created_by, updated_by)
  SELECT @t, @cmd, 'TX-OPENING-ACME', 'RECEIVE', 'OPENING_BALANCE', '2026-12-01 06:00:00', @by, NULL, 'ACTIVE', @by, @by FROM DUAL
  WHERE @seeded = 0;
SET @tx = (SELECT id FROM `inventory_transaction` WHERE tenant_id = @t AND transaction_number = 'TX-OPENING-ACME');

INSERT INTO `stock_balance` (tenant_id, facility_ref, owner_id, item_ref, location_ref, hu_id, lot_id, status_id, stock_key, base_uom, on_hand, allocated, held, lifecycle_status, created_by, updated_by)
  SELECT @t, v.facility, @owner, v.item, v.location, v.hu, v.lot, v.status,
         UNHEX(SHA2(CONCAT_WS('|', v.facility, @owner, v.item, v.location, COALESCE(v.hu, ''), COALESCE(v.lot, ''), v.status), 256)),
         'EA', v.qty, 0, 0, 'ACTIVE', @by, @by
  FROM (
    SELECT 1 AS n, 'DC-CHI' AS facility, 'MILK-WHOLE-1L' AS item, 'WH-CHI-COLD-1-C-01' AS location, NULL AS hu, @milkA AS lot, @avail AS status, 120 AS qty
    UNION ALL SELECT 2, 'DC-CHI', 'MILK-WHOLE-1L', 'WH-CHI-COLD-1-C-01', NULL, @milkB, @avail, 60
    UNION ALL SELECT 3, 'DC-CHI', 'COLA-330-CAN', 'WH-CHI-RES-A-R01-01-1', @hu1, @cola, @avail, 480
    UNION ALL SELECT 4, 'DC-CHI', 'COLA-330-CAN', 'WH-CHI-PICK-A-A01-01-A', NULL, @cola, @avail, 96
    UNION ALL SELECT 5, 'DC-CHI', 'COLA-330-CAN', 'WH-CHI-QA-QA-01', NULL, @cola, @damaged, 12
    UNION ALL SELECT 6, 'DC-CHI', 'CLOTH-MICROFIBER-3PK', 'WH-CHI-PICK-A-A02-01-A', NULL, NULL, @avail, 200
    UNION ALL SELECT 7, 'DC-CHI', 'PAINT-WHITE-1L', 'WH-CHI-PICK-A-A02-01-A', NULL, @paint, @avail, 48
    UNION ALL SELECT 8, 'DC-CHI', 'POWERBANK-10K', 'WH-CHI-PICK-A-A02-01-A', NULL, NULL, @avail, 3
  ) v
  WHERE @seeded = 0
  ORDER BY v.n;
INSERT INTO `inventory_ledger` (tenant_id, transaction_id, line_number, balance_id, delta_on_hand, delta_allocated, delta_held,
                                before_on_hand, after_on_hand, before_allocated, after_allocated, before_held, after_held, lifecycle_status, created_by, updated_by)
  SELECT @t, @tx, ROW_NUMBER() OVER (ORDER BY b.id), b.id, b.on_hand, 0, 0, 0, b.on_hand, 0, 0, 0, 0, 'ACTIVE', @by, @by
  FROM `stock_balance` b WHERE b.tenant_id = @t AND @seeded = 0;
SET @pb = (SELECT id FROM `stock_balance` WHERE tenant_id = @t AND item_ref = 'POWERBANK-10K' AND location_ref = 'WH-CHI-PICK-A-A02-01-A' AND status_id = @avail AND hu_id IS NULL);
INSERT INTO `serial_stock` (tenant_id, owner_id, item_ref, serial_number, balance_id, facility_ref, status, lifecycle_status, created_by, updated_by)
  SELECT @t, @owner, 'POWERBANK-10K', s.sn, @pb, 'DC-CHI', 'IN_STOCK', 'ACTIVE', @by, @by
  FROM (SELECT 'PB-1001' AS sn UNION ALL SELECT 'PB-1002' UNION ALL SELECT 'PB-1003') s
  WHERE @seeded = 0;

-- ======================================================================== GLOBEX
SET @t = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f';
INSERT INTO `stock_status` (tenant_id, status_code, description, allocatable, sellable, lifecycle_status, created_by, updated_by)
  SELECT @t, s.status_code, s.description, s.allocatable, s.sellable, 'ACTIVE', @by, @by FROM `stock_status` s
  WHERE s.tenant_id = '00000000-0000-0000-0000-000000000000' AND s.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `stock_status` x WHERE x.tenant_id = @t AND x.status_code = s.status_code);
INSERT INTO `inventory_owner` (tenant_id, owner_ref, owner_code, status, lifecycle_status, created_by, updated_by)
  SELECT @t, 'GLX-UK', 'GLX-UK', 'OPEN', 'ACTIVE', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `inventory_owner` WHERE tenant_id = @t AND owner_code = 'GLX-UK');
SET @owner = (SELECT id FROM `inventory_owner` WHERE tenant_id = @t AND owner_code = 'GLX-UK');
SET @avail = (SELECT id FROM `stock_status` WHERE tenant_id = @t AND status_code = 'AVAILABLE');
INSERT INTO `inventory_lot` (tenant_id, owner_id, item_ref, lot_code, manufactured_on, expires_on, origin_country, lifecycle_status, created_by, updated_by)
  SELECT @t, @owner, 'BOLT-M8X40-ZN', 'L-BOLT-2609', '2026-09-14', NULL, 'GB', 'ACTIVE', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `inventory_lot` WHERE tenant_id = @t AND owner_id = @owner AND item_ref = 'BOLT-M8X40-ZN' AND lot_code = 'L-BOLT-2609');
SET @bolt = (SELECT id FROM `inventory_lot` WHERE tenant_id = @t AND owner_id = @owner AND item_ref = 'BOLT-M8X40-ZN' AND lot_code = 'L-BOLT-2609');
SET @seeded = (SELECT COUNT(*) FROM `inventory_command` WHERE tenant_id = @t AND source_reference = 'OPENING-BALANCE');
INSERT INTO `inventory_command` (tenant_id, command_id, command_type, source_system, source_reference, request_hash, status, committed_at, lifecycle_status, created_by, updated_by)
  SELECT @t, UNHEX(MD5('globex-opening-balance')), 'RECEIVE', 'MIGRATION', 'OPENING-BALANCE', UNHEX(SHA2('globex-opening-balance', 256)), 'COMMITTED', '2026-12-01 06:00:00', 'ACTIVE', @by, @by FROM DUAL
  WHERE @seeded = 0;
SET @cmd = (SELECT id FROM `inventory_command` WHERE tenant_id = @t AND source_reference = 'OPENING-BALANCE');
INSERT INTO `inventory_transaction` (tenant_id, command_id, transaction_number, transaction_type, reason_code, occurred_at, actor_subject, reversal_of, lifecycle_status, created_by, updated_by)
  SELECT @t, @cmd, 'TX-OPENING-GLOBEX', 'RECEIVE', 'OPENING_BALANCE', '2026-12-01 06:00:00', @by, NULL, 'ACTIVE', @by, @by FROM DUAL
  WHERE @seeded = 0;
SET @tx = (SELECT id FROM `inventory_transaction` WHERE tenant_id = @t AND transaction_number = 'TX-OPENING-GLOBEX');
INSERT INTO `stock_balance` (tenant_id, facility_ref, owner_id, item_ref, location_ref, hu_id, lot_id, status_id, stock_key, base_uom, on_hand, allocated, held, lifecycle_status, created_by, updated_by)
  SELECT @t, 'DC-MAN', @owner, 'BOLT-M8X40-ZN', 'WH-MAN-PICK-AA-01', NULL, @bolt, @avail,
         UNHEX(SHA2(CONCAT_WS('|', 'DC-MAN', @owner, 'BOLT-M8X40-ZN', 'WH-MAN-PICK-AA-01', '', @bolt, @avail), 256)),
         'EA', 1000, 0, 0, 'ACTIVE', @by, @by FROM DUAL
  WHERE @seeded = 0;
INSERT INTO `inventory_ledger` (tenant_id, transaction_id, line_number, balance_id, delta_on_hand, delta_allocated, delta_held,
                                before_on_hand, after_on_hand, before_allocated, after_allocated, before_held, after_held, lifecycle_status, created_by, updated_by)
  SELECT @t, @tx, ROW_NUMBER() OVER (ORDER BY b.id), b.id, b.on_hand, 0, 0, 0, b.on_hand, 0, 0, 0, 0, 'ACTIVE', @by, @by
  FROM `stock_balance` b WHERE b.tenant_id = @t AND @seeded = 0;
