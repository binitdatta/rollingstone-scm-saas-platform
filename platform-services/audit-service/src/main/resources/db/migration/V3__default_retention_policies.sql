-- Platform-wide default retention per audit category (tenant_id NULL = applies to every tenant unless a tenant has
-- its own policy for that category). Online = queryable in MySQL; archive = kept in immutable object storage.
-- These are illustrative defaults for the POC; real values come from legal/compliance (SOX: 7 years = 2555 days).
INSERT INTO audit_retention_policy
    (policy_code, tenant_id, event_category, online_retention_days, archive_retention_days, enabled, approved_by, effective_at)
VALUES
    ('GLOBAL-AUTHENTICATION', NULL, 'AUTHENTICATION',  90,  400, TRUE, 'baseline-migration V3', '2026-01-01 00:00:00'),
    ('GLOBAL-AUTHORIZATION',  NULL, 'AUTHORIZATION',   90,  400, TRUE, 'baseline-migration V3', '2026-01-01 00:00:00'),
    ('GLOBAL-ADMINISTRATION', NULL, 'ADMINISTRATION', 400, 2555, TRUE, 'baseline-migration V3', '2026-01-01 00:00:00'),
    ('GLOBAL-CONFIGURATION',  NULL, 'CONFIGURATION',  400, 2555, TRUE, 'baseline-migration V3', '2026-01-01 00:00:00'),
    ('GLOBAL-BUSINESS',       NULL, 'BUSINESS',       400, 2555, TRUE, 'baseline-migration V3', '2026-01-01 00:00:00'),
    ('GLOBAL-INTEGRATION',    NULL, 'INTEGRATION',     30,   90, TRUE, 'baseline-migration V3', '2026-01-01 00:00:00'),
    ('GLOBAL-DATA_ACCESS',    NULL, 'DATA_ACCESS',    180,  730, TRUE, 'baseline-migration V3', '2026-01-01 00:00:00'),
    ('GLOBAL-AI',             NULL, 'AI',             180, 2555, TRUE, 'baseline-migration V3', '2026-01-01 00:00:00'),
    ('GLOBAL-SYSTEM',         NULL, 'SYSTEM',          30,   90, TRUE, 'baseline-migration V3', '2026-01-01 00:00:00');
