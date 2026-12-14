-- =====================================================================================================================
-- DEV / TEST SEED DATA - loaded only by the 'local' and 'test' profiles (Flyway location classpath:db/seed-dev).
-- NEVER part of a production deployment: production catalog data is managed through the API by platform admins.
--
-- Repeatable migration: Flyway re-runs it whenever this file changes. Every INSERT is a no-op on its natural key
-- (ON DUPLICATE KEY UPDATE <key> = <key>), so re-running never overwrites data that was changed through the API.
-- We deliberately do NOT use INSERT IGNORE: it would also silently swallow FK violations and truncation.
--
-- Fixed public ids so Postman collections, the UI guide and the Keycloak realm (tenant_id claims) line up:
--   ACME Retail          7c9e6679-7425-40de-944b-e07fc1f90ae7  ACTIVE   ENTERPRISE plan
--   Globex Distribution  3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f  ACTIVE   PROFESSIONAL plan
--   Initech 3PL          9a1b2c3d-4e5f-4a6b-8c7d-8e9f0a1b2c3d  PENDING  no subscription -> provisioning fails (demo)
-- =====================================================================================================================

-- ---------------------------------------------------------------- catalog: modules (one per bounded context family)
INSERT INTO platform_module (module_code, module_name, description, enabled) VALUES
 ('MDM',             'Master Data Management',      'Items, locations, partners, organizations and reference data', TRUE),
 ('SUPPLIER_PORTAL', 'Supplier Portal',             'Supplier onboarding, ASNs, collaboration and scorecards', TRUE),
 ('PLANNING',        'Demand & Supply Planning',    'Forecasting, replenishment and S&OP', TRUE),
 ('PROCUREMENT',     'Procurement',                 'Requisitions, purchase orders and receipts matching', TRUE),
 ('OMS',             'Order Management',            'Order capture, orchestration, sourcing and promising', TRUE),
 ('WMS_INBOUND',     'WMS - Inbound',               'Dock scheduling, receiving, putaway', TRUE),
 ('WMS_INVENTORY',   'WMS - Inventory',             'Stock, lots, serials, cycle counts, adjustments', TRUE),
 ('WMS_OUTBOUND',    'WMS - Outbound',              'Allocation, picking, packing, shipping', TRUE),
 ('WAVE',            'Wave & Work Planning',        'Wave building, release and task interleaving', TRUE),
 ('YARD',            'Yard Management',             'Gate, trailer moves and yard visibility', TRUE),
 ('WES',             'Warehouse Execution',         'Automation orchestration (AMR, conveyors, sorters)', TRUE),
 ('LABOR',           'Labor Management',            'Engineered standards, productivity and incentives', TRUE),
 ('TMS',             'Transportation Management',   'Load planning, carrier selection, tendering, freight audit', TRUE),
 ('LAST_MILE',       'Last Mile Delivery',          'Route optimization, proof of delivery, driver app', TRUE),
 ('RETURNS',         'Returns Management',          'RMA, disposition and refurbishment', TRUE),
 ('STORE_OPS',       'Store Operations',            'Store receiving, replenishment and BOPIS', TRUE),
 ('QUALITY',         'Quality Management',          'Inspections, holds, non-conformance and CAPA', TRUE),
 ('FINANCE_3PL',     '3PL Billing',                 'Activity-based billing, storage and handling charges', TRUE),
 ('INTEGRATION',     'Integration Hub',             'EDI, APIs, webhooks and partner connectivity', TRUE),
 ('ANALYTICS',       'Analytics',                   'Operational dashboards and KPI data products', TRUE),
 ('AI_AGENTS',       'Agentic AI Workforce',        '24/7 AI agents operating supply chain workflows', TRUE)
ON DUPLICATE KEY UPDATE module_code = platform_module.module_code;

-- ---------------------------------------------------------------- catalog: plans
INSERT INTO subscription_plan (plan_code, plan_name, enabled) VALUES
 ('ESSENTIALS',   'Essentials - single-site warehouse', TRUE),
 ('PROFESSIONAL', 'Professional - multi-site distribution', TRUE),
 ('ENTERPRISE',   'Enterprise - full supply chain suite', TRUE)
ON DUPLICATE KEY UPDATE plan_code = subscription_plan.plan_code;

-- ---------------------------------------------------------------- catalog: plan contents with default limits
INSERT INTO plan_module (plan_id, module_code, limits_json)
SELECT p.plan_id, m.module_code, JSON_OBJECT('maxFacilities', 2, 'maxUsers', 50)
  FROM subscription_plan p JOIN platform_module m
 WHERE p.plan_code = 'ESSENTIALS'
   AND m.module_code IN ('MDM','OMS','WMS_INBOUND','WMS_INVENTORY','WMS_OUTBOUND','INTEGRATION')
ON DUPLICATE KEY UPDATE plan_id = plan_module.plan_id;

INSERT INTO plan_module (plan_id, module_code, limits_json)
SELECT p.plan_id, m.module_code, JSON_OBJECT('maxFacilities', 10, 'maxUsers', 500)
  FROM subscription_plan p JOIN platform_module m
 WHERE p.plan_code = 'PROFESSIONAL'
   AND m.module_code IN ('MDM','OMS','WMS_INBOUND','WMS_INVENTORY','WMS_OUTBOUND','INTEGRATION',
                         'PROCUREMENT','SUPPLIER_PORTAL','WAVE','YARD','LABOR','TMS','RETURNS','QUALITY','ANALYTICS')
ON DUPLICATE KEY UPDATE plan_id = plan_module.plan_id;

INSERT INTO plan_module (plan_id, module_code, limits_json)
SELECT p.plan_id, m.module_code, JSON_OBJECT('maxFacilities', 250, 'maxUsers', 20000)
  FROM subscription_plan p JOIN platform_module m
 WHERE p.plan_code = 'ENTERPRISE'
ON DUPLICATE KEY UPDATE plan_id = plan_module.plan_id;

-- ---------------------------------------------------------------- tenants
INSERT INTO tenant (public_id, tenant_code, tenant_name, status, isolation_mode, default_locale, default_currency,
                    time_zone, created_by, updated_by) VALUES
 ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME',    'ACME Retail',         'ACTIVE',  'DEDICATED_DATABASE', 'en-US', 'USD', 'America/Chicago', 'seed:dev', 'seed:dev'),
 ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX',  'Globex Distribution', 'ACTIVE',  'SHARED',             'de-DE', 'EUR', 'Europe/Berlin',   'seed:dev', 'seed:dev'),
 ('9a1b2c3d-4e5f-4a6b-8c7d-8e9f0a1b2c3d', 'INITECH', 'Initech 3PL',         'PENDING', 'SHARED',             'en-US', 'USD', 'America/New_York','seed:dev', NULL)
ON DUPLICATE KEY UPDATE tenant_code = tenant.tenant_code;

-- ---------------------------------------------------------------- subscriptions (INITECH intentionally has none)
INSERT INTO tenant_subscription (tenant_id, plan_id, status, starts_at, ends_at, external_contract_ref)
SELECT t.tenant_id, p.plan_id, 'ACTIVE', '2026-01-01 00:00:00.000000', NULL, 'CRM-ACME-2026-001'
  FROM tenant t JOIN subscription_plan p ON p.plan_code = 'ENTERPRISE'
 WHERE t.tenant_code = 'ACME'
   AND NOT EXISTS (SELECT 1 FROM tenant_subscription s WHERE s.tenant_id = t.tenant_id);

INSERT INTO tenant_subscription (tenant_id, plan_id, status, starts_at, ends_at, external_contract_ref)
SELECT t.tenant_id, p.plan_id, 'ACTIVE', '2026-06-01 00:00:00.000000', '2027-06-01 00:00:00.000000', 'CRM-GLOBEX-2026-014'
  FROM tenant t JOIN subscription_plan p ON p.plan_code = 'PROFESSIONAL'
 WHERE t.tenant_code = 'GLOBEX'
   AND NOT EXISTS (SELECT 1 FROM tenant_subscription s WHERE s.tenant_id = t.tenant_id);

-- ---------------------------------------------------------------- entitlements of the ACTIVE tenants (= their plan)
INSERT INTO tenant_entitlement (tenant_id, module_code, enabled, valid_from, valid_until, limits_json)
SELECT s.tenant_id, pm.module_code, TRUE, s.starts_at, s.ends_at, pm.limits_json
  FROM tenant_subscription s
  JOIN tenant t ON t.tenant_id = s.tenant_id AND t.tenant_code IN ('ACME','GLOBEX')
  JOIN plan_module pm ON pm.plan_id = s.plan_id
ON DUPLICATE KEY UPDATE tenant_id = tenant_entitlement.tenant_id;

-- ---------------------------------------------------------------- data placements of the ACTIVE tenants
-- ACME is DEDICATED_DATABASE (own schema per service); GLOBEX is SHARED (row-level isolation in the shared schema).
INSERT INTO tenant_database_registry (tenant_id, service_code, database_host, database_name, credential_secret_ref, region_code, status)
SELECT e.tenant_id, e.module_code, 'localhost:3306',
       CASE t.isolation_mode WHEN 'SHARED' THEN CONCAT('scm_', LOWER(e.module_code), '_db')
                             ELSE CONCAT('scm_', LOWER(e.module_code), '_', LOWER(t.tenant_code)) END,
       CONCAT('vault://scm/local/', LOWER(e.module_code), '/', IF(t.isolation_mode = 'SHARED', 'shared', LOWER(t.tenant_code))),
       IF(t.tenant_code = 'GLOBEX', 'eu-central-1', 'us-east-1'), 'ACTIVE'
  FROM tenant_entitlement e JOIN tenant t ON t.tenant_id = e.tenant_id AND t.tenant_code IN ('ACME','GLOBEX')
ON DUPLICATE KEY UPDATE tenant_id = tenant_database_registry.tenant_id;

-- ---------------------------------------------------------------- organizations
-- Parents first (FK on (tenant_id, parent_organization_id)).
INSERT INTO organization (tenant_id, public_id, parent_organization_id, organization_code, organization_name,
                          organization_type, status, tax_identifier, country_code)
SELECT t.tenant_id, o.public_id, NULL, o.code, o.name, 'ENTERPRISE', 'ACTIVE', NULL, o.country
  FROM tenant t JOIN (
        SELECT 'ACME' AS tenant_code, 'd1f0a3b2-1c4e-4f6a-9b8d-0e1f2a3b4c5d' AS public_id, 'ACME-GROUP' AS code, 'ACME Retail Group' AS name, 'US' AS country
        UNION ALL
        SELECT 'GLOBEX', 'e2a1b4c3-2d5f-4a7b-8c9e-1f2a3b4c5d6e', 'GLOBEX-GROUP', 'Globex Distribution Group', 'DE'
       ) o ON o.tenant_code = t.tenant_code
ON DUPLICATE KEY UPDATE organization_code = organization.organization_code;

INSERT INTO organization (tenant_id, public_id, parent_organization_id, organization_code, organization_name,
                          organization_type, status, tax_identifier, country_code)
SELECT t.tenant_id, o.public_id, parent.organization_id, o.code, o.name, 'LEGAL_ENTITY', 'ACTIVE', o.tax_id, o.country
  FROM tenant t
  JOIN (
        SELECT 'ACME' AS tenant_code, 'ACME-GROUP' AS parent_code, 'a3b2c5d4-3e6a-4b8c-9d0f-2a3b4c5d6e7f' AS public_id, 'ACME-US' AS code, 'ACME Retail USA, Inc.' AS name, '84-1234567' AS tax_id, 'US' AS country
        UNION ALL
        SELECT 'ACME', 'ACME-GROUP', 'b4c3d6e5-4f7b-4c9d-8e1a-3b4c5d6e7f8a', 'ACME-CA', 'ACME Retail Canada Ltd.', '123456789RC0001', 'CA'
        UNION ALL
        SELECT 'GLOBEX', 'GLOBEX-GROUP', 'c5d4e7f6-5a8c-4d0e-9f2b-4c5d6e7f8a9b', 'GLOBEX-DE', 'Globex Distribution GmbH', 'DE123456789', 'DE'
       ) o ON o.tenant_code = t.tenant_code
  JOIN organization parent ON parent.tenant_id = t.tenant_id AND parent.organization_code = o.parent_code
ON DUPLICATE KEY UPDATE organization_code = organization.organization_code;

INSERT INTO organization (tenant_id, public_id, parent_organization_id, organization_code, organization_name,
                          organization_type, status, tax_identifier, country_code)
SELECT t.tenant_id, 'f6e5d8c7-6b9d-4e1f-8a3c-5d6e7f8a9b0c', parent.organization_id, 'ACME-US-DC', 'ACME US Distribution Centers',
       'DIVISION', 'ACTIVE', NULL, 'US'
  FROM tenant t JOIN organization parent ON parent.tenant_id = t.tenant_id AND parent.organization_code = 'ACME-US'
 WHERE t.tenant_code = 'ACME'
ON DUPLICATE KEY UPDATE organization_code = organization.organization_code;

-- ---------------------------------------------------------------- business units
INSERT INTO business_unit (tenant_id, organization_id, public_id, unit_code, unit_name, status)
SELECT o.tenant_id, o.organization_id, b.public_id, b.code, b.name, 'ACTIVE'
  FROM organization o JOIN (
        SELECT 'ACME-US' AS org_code, '0a1b2c3d-7e8f-4a9b-8c0d-1e2f3a4b5c6d' AS public_id, 'STORES' AS code, 'Store Network' AS name
        UNION ALL
        SELECT 'ACME-US', '1b2c3d4e-8f9a-4b0c-9d1e-2f3a4b5c6d7e', 'ECOM', 'E-commerce Fulfilment'
        UNION ALL
        SELECT 'GLOBEX-DE', '2c3d4e5f-9a0b-4c1d-8e2f-3a4b5c6d7e8f', 'CONTRACT-LOGISTICS', 'Contract Logistics'
       ) b ON b.org_code = o.organization_code
ON DUPLICATE KEY UPDATE unit_code = business_unit.unit_code;

-- ---------------------------------------------------------------- tenant configuration & feature flags
INSERT INTO tenant_configuration (tenant_id, configuration_key, configuration_value, description, updated_by)
SELECT t.tenant_id, c.k, c.v, c.d, 'seed:dev'
  FROM tenant t JOIN (
        SELECT 'ACME' AS tenant_code, 'localization.locale' AS k, JSON_QUOTE('en-US') AS v, 'Default UI locale' AS d
        UNION ALL SELECT 'ACME', 'localization.currency', JSON_QUOTE('USD'), 'Default currency'
        UNION ALL SELECT 'ACME', 'localization.time-zone', JSON_QUOTE('America/Chicago'), 'Default time zone'
        UNION ALL SELECT 'ACME', 'inventory.rotation-policy', JSON_QUOTE('FEFO'), 'Grocery: first-expired-first-out'
        UNION ALL SELECT 'ACME', 'security.session-idle-timeout-minutes', CAST(20 AS JSON), 'Stricter than platform default'
        UNION ALL SELECT 'GLOBEX', 'localization.locale', JSON_QUOTE('de-DE'), 'Default UI locale'
        UNION ALL SELECT 'GLOBEX', 'localization.currency', JSON_QUOTE('EUR'), 'Default currency'
        UNION ALL SELECT 'GLOBEX', 'localization.time-zone', JSON_QUOTE('Europe/Berlin'), 'Default time zone'
        UNION ALL SELECT 'GLOBEX', 'inventory.rotation-policy', JSON_QUOTE('FIFO'), 'Default rotation'
       ) c ON c.tenant_code = t.tenant_code
ON DUPLICATE KEY UPDATE configuration_key = tenant_configuration.configuration_key;

INSERT INTO tenant_feature_flag (tenant_id, feature_code, enabled, configuration)
SELECT t.tenant_id, f.code, f.enabled, f.cfg
  FROM tenant t JOIN (
        SELECT 'ACME' AS tenant_code, 'wms.wave-planning-v2' AS code, TRUE AS enabled, JSON_OBJECT('rolloutPercent', 100) AS cfg
        UNION ALL SELECT 'ACME', 'ai.replenishment-agent', TRUE, JSON_OBJECT('autonomy', 'SUGGEST_ONLY')
        UNION ALL SELECT 'GLOBEX', 'wms.wave-planning-v2', FALSE, NULL
       ) f ON f.tenant_code = t.tenant_code
ON DUPLICATE KEY UPDATE feature_code = tenant_feature_flag.feature_code;

-- ---------------------------------------------------------------- trusted identity provider (local Keycloak realm)
INSERT INTO tenant_identity_provider (tenant_id, issuer_uri, realm_name, provider_type, expected_audience, tenant_claim_name, enabled)
SELECT t.tenant_id, 'http://localhost:8080/realms/rollingstone-scm', 'rollingstone-scm', 'KEYCLOAK', 'scm-platform-service', 'tenant_id', TRUE
  FROM tenant t
 WHERE t.tenant_code IN ('ACME','GLOBEX')
ON DUPLICATE KEY UPDATE tenant_id = tenant_identity_provider.tenant_id;
