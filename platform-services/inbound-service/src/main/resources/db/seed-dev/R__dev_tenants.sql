-- Local profile only (db/seed-dev). Re-runnable: rows are inserted only when missing. Seeded rows have no outbox
-- events: they stand for data that existed before this service.
--
-- Both demo tenants get the platform's inbound order types (STANDARD, ASN_REQUIRED, DIRECT), in scm_inbound_db, and
-- are registered in scm_asn_db too (its tables reference its own tenant_registry).
-- There are no demo ASNs or receipts: the intern guide starts from the purchase orders of purchase-order-service
-- (PO-DEMO-0002 is ISSUED: 300 CS12 MILK-WHOLE-1L to DC-CHI). Locations in WH-CHI (warehouse-config-service):
-- receiving WH-CHI-RCV-RCV-01, cold storage WH-CHI-COLD-1-C-01, reserve WH-CHI-RES-A-R01-01-2.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME', 'ACTIVE', 0),
  ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX', 'ACTIVE', 0);

INSERT IGNORE INTO scm_asn_db.tenant_registry (tenant_id, tenant_code, status, source_version, synchronized_at)
  SELECT tenant_id, tenant_code, status, source_version, synchronized_at FROM tenant_registry;

INSERT INTO `inbound_order_type` (tenant_id, code, name, requires_asn, putaway_required, lifecycle_status, created_by, updated_by)
  SELECT t.tenant_id, p.code, p.name, p.requires_asn, p.putaway_required, 'ACTIVE', 'system:dev-seed', 'system:dev-seed'
  FROM `inbound_order_type` p
  JOIN tenant_registry t ON t.tenant_id IN ('7c9e6679-7425-40de-944b-e07fc1f90ae7', '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f')
  WHERE p.tenant_id = '00000000-0000-0000-0000-000000000000' AND p.lifecycle_status = 'ACTIVE'
    AND NOT EXISTS (SELECT 1 FROM `inbound_order_type` x WHERE x.tenant_id = t.tenant_id AND x.code = p.code);
