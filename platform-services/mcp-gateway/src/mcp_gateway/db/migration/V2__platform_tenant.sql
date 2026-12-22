-- The platform pseudo-tenant. Its rows are the template catalog: the MCP servers and tools the gateway offers, which
-- the gateway copies into each tenant when the tenant becomes ACTIVE (and re-versions when the code's catalog changes).
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
