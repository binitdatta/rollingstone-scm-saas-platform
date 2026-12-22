-- Local profile only (db/seed-dev). Re-runnable: rows are inserted only when missing.
--
-- Both demo tenants are registered, so the gateway works before the platform's tenant events arrive. Their servers,
-- tools and the demo agents' grants are written by the gateway itself at start-up (catalog sync + dev grants).
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME', 'ACTIVE', 0),
  ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX', 'ACTIVE', 0);
