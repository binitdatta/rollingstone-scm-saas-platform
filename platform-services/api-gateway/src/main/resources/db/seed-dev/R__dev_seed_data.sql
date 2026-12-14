-- Local demo configuration (profile "local" only). INSERT IGNORE: re-running never duplicates or overwrites.
-- This is the WORKING COPY. Traffic only ever follows a PUBLISHED revision: on first start the local bootstrap
-- (DevBootstrap.java) snapshots this working copy into revision 1 and publishes it, as "dev-seed".

-- Tenants (the Kafka tenant sync keeps status in step with platform-management-service afterwards)
INSERT IGNORE INTO tenant_gateway_config (tenant_id, tenant_code, status) VALUES
 ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 'ACME', 'ACTIVE'),
 ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'GLOBEX', 'ACTIVE');

-- Upstream services (global registry). Only scheme, host and port of target_uri are used.
INSERT IGNORE INTO upstream_service (service_id, service_code, service_name, target_uri, connect_timeout_ms, response_timeout_ms) VALUES
 (1, 'platform-management', 'Platform Management Service', 'http://localhost:7101', 2000, 15000),
 (2, 'audit', 'Audit Service', 'http://localhost:7102', 2000, 15000),
 (3, 'demo-offline', 'Nothing listens here - circuit breaker demo', 'http://localhost:7999', 500, 2000);

-- Trusted issuers: who may issue tokens for each tenant, and the audience those tokens must carry.
INSERT IGNORE INTO trusted_issuer (issuer_id, tenant_id, issuer_uri, audience) VALUES
 (1, '00000000-0000-0000-0000-000000000000', 'http://localhost:8080/realms/rollingstone-scm', 'scm-api-gateway'),
 (2, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 'http://localhost:8080/realms/rollingstone-scm', 'scm-api-gateway'),
 (3, '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'http://localhost:8080/realms/rollingstone-scm', 'scm-api-gateway');

-- Rate limit policies (token bucket: requests_per_second refill, burst_capacity bucket size)
INSERT IGNORE INTO rate_limit_policy (policy_id, tenant_id, policy_code, key_strategy, requests_per_second, burst_capacity) VALUES
 (1, '00000000-0000-0000-0000-000000000000', 'STANDARD', 'CLIENT', 50, 100),
 (2, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 'STANDARD', 'CLIENT', 20, 40),
 (3, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 'STRICT', 'CLIENT', 1, 3),
 (4, '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 'STANDARD', 'TENANT', 20, 40);

-- Routes. Public paths: /api/platform/** -> platform-management (as /api/**), /api/audit/** -> audit (as /api/**).
INSERT IGNORE INTO gateway_route (route_id, tenant_id, service_id, route_code, path_pattern, route_order, auth_mode, rate_limit_policy_id, enabled) VALUES
 (1,   '00000000-0000-0000-0000-000000000000', 1, 'platform-all',     '/api/platform/**',                     10, 'JWT', 1, TRUE),
 (2,   '00000000-0000-0000-0000-000000000000', 2, 'audit-all',        '/api/audit/**',                        20, 'JWT', 1, TRUE),
 (101, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 1, 'platform-tenants', '/api/platform/v1/tenants/**',          10, 'JWT', 2, TRUE),
 (102, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 1, 'platform-catalog', '/api/platform/v1/modules/**',          20, 'JWT', 3, TRUE),
 (103, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 2, 'audit-read',       '/api/audit/v1/audit-events/**',        30, 'JWT', 2, TRUE),
 (104, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 2, 'audit-write',      '/api/audit/v1/audit-events',           40, 'JWT', 2, TRUE),
 (105, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 3, 'demo-offline',     '/api/demo/**',                         90, 'JWT', 2, TRUE),
 (201, '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 1, 'platform-tenants', '/api/platform/v1/tenants/**',          10, 'JWT', 4, TRUE),
 (202, '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 2, 'audit-read',       '/api/audit/v1/audit-events/**',        30, 'JWT', 4, TRUE);

-- Browser (BFF) routes: the gateway UI's login session calls services; the session's access token is relayed
-- to the service (token_relay) and the session cookie is never forwarded.
INSERT IGNORE INTO gateway_route (route_id, tenant_id, service_id, route_code, path_pattern, route_order, auth_mode, rate_limit_policy_id, enabled, token_relay) VALUES
 (3,   '00000000-0000-0000-0000-000000000000', 1, 'bff-platform',     '/bff/platform/**',                     30, 'OAUTH2_SESSION', 1, TRUE, TRUE),
 (4,   '00000000-0000-0000-0000-000000000000', 2, 'bff-audit',        '/bff/audit/**',                        40, 'OAUTH2_SESSION', 1, TRUE, TRUE),
 (106, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 1, 'bff-platform',     '/bff/platform/**',                     60, 'OAUTH2_SESSION', 2, TRUE, TRUE),
 (107, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 2, 'bff-audit',        '/bff/audit/**',                        70, 'OAUTH2_SESSION', 2, TRUE, TRUE);

INSERT IGNORE INTO route_http_method (route_id, http_method) VALUES
 (3, 'GET'), (4, 'GET'), (106, 'GET'), (107, 'GET'),
 (101, 'GET'), (102, 'GET'), (103, 'GET'), (104, 'POST'), (105, 'GET'), (201, 'GET'), (202, 'GET');

-- A route that needs an OAuth scope no demo token has: shows INSUFFICIENT_SCOPE.
INSERT IGNORE INTO route_required_scope (route_id, scope_name) VALUES (104, 'scm.audit.write');

INSERT IGNORE INTO route_filter (filter_id, route_id, filter_order, filter_type, filter_config) VALUES
 (1,   1,   10, 'REWRITE_PATH',    '{"regexp": "/api/platform/(?<segment>.*)", "replacement": "/api/${segment}"}'),
 (2,   1,   20, 'REQUEST_SIZE',    '{"maxSize": "256KB"}'),
 (3,   2,   10, 'REWRITE_PATH',    '{"regexp": "/api/audit/(?<segment>.*)", "replacement": "/api/${segment}"}'),
 (4,   3,   10, 'REWRITE_PATH',    '{"regexp": "/bff/platform/(?<segment>.*)", "replacement": "/api/${segment}"}'),
 (5,   4,   10, 'REWRITE_PATH',    '{"regexp": "/bff/audit/(?<segment>.*)", "replacement": "/api/${segment}"}'),
 (111, 106, 10, 'REWRITE_PATH',    '{"regexp": "/bff/platform/(?<segment>.*)", "replacement": "/api/${segment}"}'),
 (112, 107, 10, 'REWRITE_PATH',    '{"regexp": "/bff/audit/(?<segment>.*)", "replacement": "/api/${segment}"}'),
 (101, 101, 10, 'REWRITE_PATH',    '{"regexp": "/api/platform/(?<segment>.*)", "replacement": "/api/${segment}"}'),
 (102, 101, 20, 'REMOVE_HEADER',   '{"name": "Cookie"}'),
 (103, 101, 30, 'RETRY',           '{"retries": 2}'),
 (104, 102, 10, 'REWRITE_PATH',    '{"regexp": "/api/platform/(?<segment>.*)", "replacement": "/api/${segment}"}'),
 (105, 103, 10, 'REWRITE_PATH',    '{"regexp": "/api/audit/(?<segment>.*)", "replacement": "/api/${segment}"}'),
 (106, 103, 20, 'CIRCUIT_BREAKER', '{"id": "audit"}'),
 (107, 104, 10, 'REWRITE_PATH',    '{"regexp": "/api/audit/(?<segment>.*)", "replacement": "/api/${segment}"}'),
 (108, 104, 20, 'REQUEST_SIZE',    '{"maxSize": "64KB"}'),
 (109, 105, 10, 'STRIP_PREFIX',    '{"parts": 2}'),
 (110, 105, 20, 'CIRCUIT_BREAKER', '{"id": "demo-offline"}'),
 (201, 201, 10, 'REWRITE_PATH',    '{"regexp": "/api/platform/(?<segment>.*)", "replacement": "/api/${segment}"}'),
 (202, 202, 10, 'REWRITE_PATH',    '{"regexp": "/api/audit/(?<segment>.*)", "replacement": "/api/${segment}"}');

-- API consumers: the OAuth clients allowed to call through the gateway, per tenant (default deny).
INSERT IGNORE INTO api_consumer (consumer_id, tenant_id, issuer_id, oauth_client_id, consumer_name, consumer_type, enabled) VALUES
 (1, '00000000-0000-0000-0000-000000000000', 1, 'scm-gateway-platform-app', 'Platform operations scripts', 'SERVICE', TRUE),
 (2, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 2, 'scm-gateway-acme-app', 'ACME ERP integration', 'EXTERNAL_SYSTEM', TRUE),
 (3, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 2, 'scm-gateway-acme-blocked', 'ACME partner (network-restricted)', 'EXTERNAL_SYSTEM', TRUE),
 (4, '3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 3, 'scm-gateway-globex-app', 'GLOBEX ERP integration', 'EXTERNAL_SYSTEM', TRUE),
 (5, '00000000-0000-0000-0000-000000000000', 1, 'scm-gateway-web', 'Gateway UI browser session (BFF)', 'WEB', TRUE),
 (6, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 2, 'scm-gateway-web', 'Gateway UI browser session (BFF)', 'WEB', TRUE);

INSERT IGNORE INTO consumer_route_access (tenant_id, consumer_id, route_id) VALUES
 ('00000000-0000-0000-0000-000000000000', 1, 1), ('00000000-0000-0000-0000-000000000000', 1, 2),
 ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 2, 101), ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 2, 102),
 ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 2, 103), ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 2, 104),
 ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 2, 105), ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 3, 101),
 ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 4, 201), ('3f2b8e1a-5d4c-4b9a-8e7f-1a2b3c4d5e6f', 4, 202),
 ('00000000-0000-0000-0000-000000000000', 5, 3), ('00000000-0000-0000-0000-000000000000', 5, 4),
 ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 6, 106), ('7c9e6679-7425-40de-944b-e07fc1f90ae7', 6, 107);

-- Network rules: the "blocked" partner may not call from this machine (localhost), shows NETWORK_DENIED.
INSERT IGNORE INTO network_access_rule (rule_id, tenant_id, consumer_id, cidr, action, priority) VALUES
 (1, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 3, '127.0.0.0/8', 'DENY', 100),
 (2, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 3, '::1/128', 'DENY', 100);

-- CORS: the future Angular portal may call ACME's APIs from the browser.
INSERT IGNORE INTO cors_policy (cors_policy_id, tenant_id, origin_uri, allowed_methods, allowed_headers, allow_credentials, max_age_seconds) VALUES
 (1, '7c9e6679-7425-40de-944b-e07fc1f90ae7', 'http://localhost:4200', '["GET", "POST"]', '["Authorization", "Content-Type", "Idempotency-Key", "X-Correlation-Id"]', FALSE, 600);
