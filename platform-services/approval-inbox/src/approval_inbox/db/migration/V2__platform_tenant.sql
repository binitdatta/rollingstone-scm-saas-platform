-- The platform pseudo-tenant. The inbox gives every ACTIVE tenant its default approval policies (approval_inbox/policies.py)
-- when the tenant becomes ACTIVE; the platform tenant itself has no requests.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('00000000-0000-0000-0000-000000000000', 'PLATFORM', 'ACTIVE', 0);
