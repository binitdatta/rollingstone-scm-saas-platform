import json, hashlib, sys
out = sys.argv[1]
T_ACME = '7c9e6679-7425-40de-944b-e07fc1f90ae7'
T_GLX = '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f'
BY = 'system:dev-seed'
snap = {"poNumber": "PO-DEMO-0002", "revision": 1, "status": "ISSUED", "orderTypeCode": "REPLENISHMENT",
        "organizationCode": "ACME-NA-PROC", "legalEntityCode": "ACME-US", "supplierCode": "SUP-PRAIRIE",
        "supplierSiteCode": "MAD-PLANT", "currencyCode": "USD", "paymentTermCode": "NET30", "incotermCode": "FOB",
        "orderDate": "2026-12-15", "subtotal": 3270, "taxTotal": 0, "chargeTotal": 0, "discountTotal": 0, "grandTotal": 3270,
        "addresses": [{"role": "SHIP_TO", "code": "DC-CHI", "partyName": "Acme Chicago DC", "line1": "1200 W Fulton Market",
                       "city": "Chicago", "subdivision": "IL", "postalCode": "60607", "countryCode": "US"}],
        "lines": [{"lineNumber": 1, "itemCode": "MILK-WHOLE-1L", "supplierSku": "PF-WM1L-12", "description": "Whole milk 1 L, case of 12",
                   "quantity": 300, "uomCode": "CS12", "baseUnitsPerUom": 12, "unitPrice": 10.9, "lineTotal": 3270,
                   "schedules": [{"scheduleNumber": 1, "facilityCode": "DC-CHI", "quantity": 300, "requestedDeliveryDate": "2027-01-08"}]}],
        "charges": []}
text = json.dumps(snap, separators=(',', ':'))
canon = json.dumps(snap, sort_keys=True, separators=(',', ':'), ensure_ascii=False)
sha = hashlib.sha256(canon.encode()).hexdigest()

def types(t):
    return f"""INSERT INTO `purchase_order_type` (tenant_id, code, name, requires_approval, allow_over_receipt, approval_threshold, over_receipt_pct, under_receipt_pct, lifecycle_status, created_by, updated_by)
  SELECT '{t}', p.code, p.name, p.requires_approval, p.allow_over_receipt, p.approval_threshold, p.over_receipt_pct, p.under_receipt_pct, 'ACTIVE', '{BY}', '{BY}'
  FROM `purchase_order_type` p WHERE p.tenant_id = '00000000-0000-0000-0000-000000000000' AND p.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `purchase_order_type` x WHERE x.tenant_id = '{t}' AND x.code = p.code);
"""

def order(number, type_code, supplier, site, status, total, item, sku, desc, qty, uom, base, price, contract, delivery, over, under, hist, rev):
    s = f"""
-- {number}: {status}
INSERT INTO `purchase_order` (tenant_id, po_number, order_type_id, organization_ref, legal_entity_ref, supplier_ref, supplier_site_ref, buyer_subject, currency_code, payment_term_code, incoterm_code, order_date, status, submitted_by, revision_number, subtotal, tax_total, charge_total, discount_total, grand_total, lifecycle_status, created_by, updated_by)
  SELECT @t, '{number}', (SELECT id FROM `purchase_order_type` WHERE tenant_id = @t AND code = '{type_code}'), 'ACME-NA-PROC', 'ACME-US', '{supplier}', '{site}', @by, 'USD', 'NET30', 'FOB', '2026-12-15', '{status}', {"@by" if status != "DRAFT" else "NULL"}, 1, {total}, 0, 0, 0, {total}, 'ACTIVE', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `purchase_order` WHERE tenant_id = @t AND po_number = '{number}');
SET @po = (SELECT id FROM `purchase_order` WHERE tenant_id = @t AND po_number = '{number}');
SET @fresh = (SELECT COUNT(*) = 0 FROM `purchase_order_line` WHERE tenant_id = @t AND po_id = @po);
INSERT INTO `purchase_order_address` (tenant_id, po_id, address_role, address_code, party_name, line1, city, subdivision, postal_code, country_code, created_by, updated_by)
  SELECT @t, @po, 'SHIP_TO', 'DC-CHI', 'Acme Chicago DC', '1200 W Fulton Market', 'Chicago', 'IL', '60607', 'US', @by, @by FROM DUAL WHERE @fresh;
INSERT INTO `purchase_order_line` (tenant_id, po_id, line_number, item_ref, supplier_item_ref, item_description, ordered_qty, cancelled_qty, received_qty, uom_code, unit_price, base_units_per_uom, contract_unit_price, discount_amount, tax_amount, line_total, status, over_receipt_pct, under_receipt_pct, created_by, updated_by)
  SELECT @t, @po, 1, '{item}', '{sku}', '{desc}', {qty}, 0, 0, '{uom}', {price}, {base}, {contract}, 0, 0, {total}, 'OPEN', {over}, {under}, @by, @by FROM DUAL WHERE @fresh;
SET @line = (SELECT id FROM `purchase_order_line` WHERE tenant_id = @t AND po_id = @po AND line_number = 1);
INSERT INTO `po_delivery_schedule` (tenant_id, po_id, po_line_id, schedule_number, destination_facility_ref, ship_to_address_id, scheduled_qty, cancelled_qty, received_qty, requested_delivery_date, status, created_by, updated_by)
  SELECT @t, @po, @line, 1, 'DC-CHI', (SELECT id FROM `purchase_order_address` WHERE tenant_id = @t AND po_id = @po AND address_code = 'DC-CHI'), {qty}, 0, 0, '{delivery}', 'OPEN', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `po_delivery_schedule` WHERE tenant_id = @t AND po_line_id = @line);
"""
    for prev, new, reason in hist:
        p = 'NULL' if prev is None else f"'{prev}'"
        s += f"""INSERT INTO `po_status_history` (tenant_id, po_id, previous_status, new_status, changed_at, actor_subject, reason_code, created_by, updated_by)
  SELECT @t, @po, {p}, '{new}', '2026-12-15 09:00:00', @by, '{reason}', @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `po_status_history` WHERE tenant_id = @t AND po_id = @po AND new_status = '{new}');
"""
    if rev:
        s += f"""INSERT INTO `po_revision` (tenant_id, po_id, revision_number, revision_reason, changed_by_subject, issued_at, snapshot_json, snapshot_sha256, created_by, updated_by)
  SELECT @t, @po, 1, 'ORIGINAL', @by, '2026-12-15 09:00:00', '{text}', UNHEX('{sha}'), @by, @by FROM DUAL
  WHERE NOT EXISTS (SELECT 1 FROM `po_revision` WHERE tenant_id = @t AND po_id = @po AND revision_number = 1);
"""
    return s

sql = f"""-- Local profile only (db/seed-dev). Re-runnable: rows are inserted only when missing, so orders moved on through the
-- API keep their state across a re-run. Seeded rows have no outbox events: they stand for data that existed before
-- this service. Codes owned by other services match their demo data (enterprise, item, supplier-service).
--
-- Both tenants get the platform's order types (STANDARD, REPLENISHMENT, SPOT, SAMPLE).
-- ACME, buyer 'system:dev-seed' (so any ACME approver may decide them):
--   PO-DEMO-0001  DRAFT   STANDARD       SUP-CANCO / DET-PLANT: 600 CS24 COLA-330-CAN (CC-330-24) at the contract
--                                        price 9.20 USD to DC-CHI on 2027-01-15. Submit it, approve it, issue it.
--   PO-DEMO-0002  ISSUED  REPLENISHMENT  SUP-PRAIRIE / MAD-PLANT: 300 CS12 MILK-WHOLE-1L (PF-WM1L-12) at 10.90 USD to
--                                        DC-CHI on 2027-01-08, revision 1 stored. Acknowledge it, receive against it.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('{T_ACME}', 'ACME', 'ACTIVE', 0),
  ('{T_GLX}', 'GLOBEX', 'ACTIVE', 0);

{types(T_ACME)}{types(T_GLX)}
-- ======================================================================== ACME demo orders
SET @t = '{T_ACME}';
SET @by = '{BY}';
{order('PO-DEMO-0001', 'STANDARD', 'SUP-CANCO', 'DET-PLANT', 'DRAFT', 5520, 'COLA-330-CAN', 'CC-330-24', 'Cola 330 ml can, case of 24', 600, 'CS24', 24, 9.2, 9.2, '2027-01-15', 5, 5, [(None, 'DRAFT', 'CREATED')], False)}
{order('PO-DEMO-0002', 'REPLENISHMENT', 'SUP-PRAIRIE', 'MAD-PLANT', 'ISSUED', 3270, 'MILK-WHOLE-1L', 'PF-WM1L-12', 'Whole milk 1 L, case of 12', 300, 'CS12', 12, 10.9, 10.9, '2027-01-08', 10, 10, [(None, 'DRAFT', 'CREATED'), ('DRAFT', 'PENDING_APPROVAL', 'SUBMITTED'), ('PENDING_APPROVAL', 'APPROVED', 'APPROVED'), ('APPROVED', 'ISSUED', 'ISSUED')], True)}"""
open(out, 'w').write(sql)
print('sha', sha)
