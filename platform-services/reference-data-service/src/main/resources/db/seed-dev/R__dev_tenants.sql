-- Local profile only. The demo tenants ACME and GLOBEX were seeded straight into the platform database, so no
-- TenantCreated event exists for them on Kafka; register them here. TemplateReconciler provisions every ACTIVE tenant
-- that has no reference data yet, exactly as it would for a tenant that arrived through tenant sync.
INSERT IGNORE INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES
  ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME', 'ACTIVE', 0),
  ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX', 'ACTIVE', 0);
