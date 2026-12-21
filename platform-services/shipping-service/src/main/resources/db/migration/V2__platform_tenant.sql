-- The platform pseudo-tenant. Shipping has no template data: carriers and their services belong to
-- carrier-master-service, and shipments always live in a tenant.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
