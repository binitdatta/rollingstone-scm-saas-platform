-- Platform staff tokens carry no tenant_id claim. Their requests are routed with the configuration of this
-- reserved pseudo-tenant (all-zero UUID), which no platform tenant event can ever create, change or disable.
INSERT INTO tenant_gateway_config (tenant_id, tenant_code, status, config_revision)
VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
