-- MySQL 8.0.16+ | API Gateway Service. Runtime counters and sessions belong in Redis.
CREATE DATABASE IF NOT EXISTS scm_gateway_db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE scm_gateway_db;
SET time_zone = '+00:00';
-- tenant_id is the platform tenant public UUID; no cross-schema foreign keys.
CREATE TABLE tenant_gateway_config (
 tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY, tenant_code VARCHAR(64) NOT NULL UNIQUE,
 status ENUM('ACTIVE','SUSPENDED','DISABLED') NOT NULL DEFAULT 'DISABLED', config_revision BIGINT UNSIGNED NOT NULL DEFAULT 0,
 updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB;
CREATE TABLE trusted_issuer (
 issuer_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 issuer_uri VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, audience VARCHAR(255) NOT NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE,
 UNIQUE(tenant_id,issuer_id), UNIQUE(tenant_id,issuer_uri,audience), FOREIGN KEY(tenant_id) REFERENCES tenant_gateway_config(tenant_id)
) ENGINE=InnoDB;
CREATE TABLE upstream_service (
 service_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, service_code VARCHAR(64) NOT NULL UNIQUE, service_name VARCHAR(150) NOT NULL,
 target_uri VARCHAR(512) NOT NULL, connect_timeout_ms INT UNSIGNED NOT NULL DEFAULT 3000, response_timeout_ms INT UNSIGNED NOT NULL DEFAULT 30000,
 enabled BOOLEAN NOT NULL DEFAULT TRUE, row_version BIGINT NOT NULL DEFAULT 0, CHECK(connect_timeout_ms > 0 AND response_timeout_ms > 0)
) ENGINE=InnoDB;
CREATE TABLE rate_limit_policy (
 policy_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 policy_code VARCHAR(64) NOT NULL, key_strategy ENUM('TENANT','CLIENT','SUBJECT','IP') NOT NULL, requests_per_second INT UNSIGNED NOT NULL, burst_capacity INT UNSIGNED NOT NULL,
 enabled BOOLEAN NOT NULL DEFAULT TRUE, UNIQUE(tenant_id,policy_id), UNIQUE(tenant_id,policy_code), FOREIGN KEY(tenant_id) REFERENCES tenant_gateway_config(tenant_id), CHECK(requests_per_second > 0 AND burst_capacity > 0)
) ENGINE=InnoDB;
CREATE TABLE gateway_route (
 route_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, service_id BIGINT UNSIGNED NOT NULL,
 route_code VARCHAR(128) NOT NULL, path_pattern VARCHAR(512) NOT NULL, host_pattern VARCHAR(255), route_order INT NOT NULL DEFAULT 0,
 auth_mode ENUM('JWT','OAUTH2_SESSION') NOT NULL DEFAULT 'JWT', token_relay BOOLEAN NOT NULL DEFAULT FALSE,
 rate_limit_policy_id BIGINT UNSIGNED, enabled BOOLEAN NOT NULL DEFAULT FALSE, row_version BIGINT NOT NULL DEFAULT 0,
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 UNIQUE(tenant_id,route_id), UNIQUE(tenant_id,route_code), FOREIGN KEY(tenant_id) REFERENCES tenant_gateway_config(tenant_id), FOREIGN KEY(service_id) REFERENCES upstream_service(service_id), FOREIGN KEY(tenant_id,rate_limit_policy_id) REFERENCES rate_limit_policy(tenant_id,policy_id), INDEX(tenant_id,enabled,route_order)
) ENGINE=InnoDB;
CREATE TABLE route_http_method (
 route_id BIGINT UNSIGNED NOT NULL, http_method ENUM('GET','POST','PUT','PATCH','DELETE','HEAD','OPTIONS') NOT NULL,
 PRIMARY KEY(route_id,http_method), FOREIGN KEY(route_id) REFERENCES gateway_route(route_id) ON DELETE CASCADE
) ENGINE=InnoDB;
CREATE TABLE route_required_scope (
 route_id BIGINT UNSIGNED NOT NULL, scope_name VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 PRIMARY KEY(route_id,scope_name), FOREIGN KEY(route_id) REFERENCES gateway_route(route_id) ON DELETE CASCADE
) ENGINE=InnoDB;
CREATE TABLE route_filter (
 filter_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, route_id BIGINT UNSIGNED NOT NULL, filter_order INT NOT NULL,
 filter_type ENUM('STRIP_PREFIX','REWRITE_PATH','REMOVE_HEADER','REQUEST_SIZE','CIRCUIT_BREAKER','RETRY') NOT NULL, filter_config JSON NOT NULL,
 UNIQUE(route_id,filter_order), FOREIGN KEY(route_id) REFERENCES gateway_route(route_id) ON DELETE CASCADE
) ENGINE=InnoDB;
CREATE TABLE api_consumer (
 consumer_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, issuer_id BIGINT UNSIGNED NOT NULL,
 oauth_client_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL, consumer_name VARCHAR(200) NOT NULL,
 consumer_type ENUM('WEB','MOBILE','EXTERNAL_SYSTEM','SERVICE','AI_AGENT') NOT NULL, enabled BOOLEAN NOT NULL DEFAULT FALSE,
 credential_secret_ref VARCHAR(512), created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), row_version BIGINT NOT NULL DEFAULT 0,
 UNIQUE(tenant_id,consumer_id), UNIQUE(tenant_id,issuer_id,oauth_client_id), FOREIGN KEY(tenant_id,issuer_id) REFERENCES trusted_issuer(tenant_id,issuer_id)
) ENGINE=InnoDB;
CREATE TABLE consumer_route_access (
 tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, consumer_id BIGINT UNSIGNED NOT NULL, route_id BIGINT UNSIGNED NOT NULL,
 granted_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), expires_at DATETIME(6),
 PRIMARY KEY(tenant_id,consumer_id,route_id), FOREIGN KEY(tenant_id,consumer_id) REFERENCES api_consumer(tenant_id,consumer_id), FOREIGN KEY(tenant_id,route_id) REFERENCES gateway_route(tenant_id,route_id)
) ENGINE=InnoDB;
CREATE TABLE cors_policy (
 cors_policy_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, origin_uri VARCHAR(512) NOT NULL,
 allowed_methods JSON NOT NULL, allowed_headers JSON NOT NULL, allow_credentials BOOLEAN NOT NULL DEFAULT FALSE, max_age_seconds INT UNSIGNED NOT NULL DEFAULT 600,
 UNIQUE(tenant_id,origin_uri), FOREIGN KEY(tenant_id) REFERENCES tenant_gateway_config(tenant_id), CHECK(NOT (origin_uri='*' AND allow_credentials=TRUE))
) ENGINE=InnoDB;
CREATE TABLE network_access_rule (
 rule_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, consumer_id BIGINT UNSIGNED,
 cidr VARCHAR(64) CHARACTER SET ascii NOT NULL, action ENUM('ALLOW','DENY') NOT NULL, priority INT NOT NULL DEFAULT 0, enabled BOOLEAN NOT NULL DEFAULT TRUE,
 FOREIGN KEY(tenant_id) REFERENCES tenant_gateway_config(tenant_id), FOREIGN KEY(tenant_id,consumer_id) REFERENCES api_consumer(tenant_id,consumer_id), INDEX(tenant_id,enabled,priority)
) ENGINE=InnoDB;
CREATE TABLE gateway_config_revision (
 revision_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, revision_no BIGINT UNSIGNED NOT NULL,
 config_snapshot JSON NOT NULL, status ENUM('DRAFT','APPROVED','PUBLISHED','REJECTED') NOT NULL DEFAULT 'DRAFT', created_by VARCHAR(255) NOT NULL, approved_by VARCHAR(255),
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), published_at DATETIME(6), UNIQUE(tenant_id,revision_no), FOREIGN KEY(tenant_id) REFERENCES tenant_gateway_config(tenant_id)
) ENGINE=InnoDB;
CREATE TABLE outbox_event (
 event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY, tenant_public_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
 aggregate_type VARCHAR(128) NOT NULL, aggregate_id VARCHAR(128) NOT NULL, aggregate_version BIGINT UNSIGNED NOT NULL, event_type VARCHAR(128) NOT NULL,
 schema_version SMALLINT UNSIGNED NOT NULL DEFAULT 1, payload JSON NOT NULL, headers JSON, occurred_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 status ENUM('PENDING','PROCESSING','PUBLISHED','FAILED') NOT NULL DEFAULT 'PENDING', attempt_count INT UNSIGNED NOT NULL DEFAULT 0, next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), lease_until DATETIME(6), published_at DATETIME(6),
 INDEX(status,next_attempt_at), INDEX(aggregate_type,aggregate_id,aggregate_version)
) ENGINE=InnoDB;
CREATE TABLE processed_event (
 consumer_name VARCHAR(128) NOT NULL, event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, processed_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), PRIMARY KEY(consumer_name,event_id)
) ENGINE=InnoDB;
CREATE TABLE idempotency_record (
 tenant_public_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, actor_key_hash BINARY(32) NOT NULL, operation_code VARCHAR(128) NOT NULL,
 idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, request_hash BINARY(32) NOT NULL, status ENUM('PROCESSING','COMPLETED','FAILED') NOT NULL DEFAULT 'PROCESSING',
 response_status SMALLINT UNSIGNED, response_reference VARCHAR(255), created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), expires_at DATETIME(6) NOT NULL,
 PRIMARY KEY(tenant_public_id,actor_key_hash,operation_code,idempotency_key), INDEX(expires_at)
) ENGINE=InnoDB;
