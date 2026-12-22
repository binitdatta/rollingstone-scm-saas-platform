-- The platform pseudo-tenant. Real tenants arrive from scm.platform.events.v1 (and the local dev seed); each ACTIVE tenant
-- gets its AI employees from agent_runtime/catalog.py.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
