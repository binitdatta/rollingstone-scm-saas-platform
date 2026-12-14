-- Baseline of database/scm_platform_db.sql (source of truth for the initial schema).
-- CREATE DATABASE / USE / SET time_zone were removed, and one invalid CHECK (see organization): Flyway connects to scm_platform_db directly and
-- the JDBC session is forced to UTC. Never edit this file after it has been applied; add V2__..., V3__... instead.
-- MySQL 8.0.16+ | Platform Management Service
CREATE TABLE tenant (
 tenant_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
 public_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
 tenant_code VARCHAR(64) NOT NULL UNIQUE,
 tenant_name VARCHAR(200) NOT NULL,
 status ENUM('PENDING','PROVISIONING','ACTIVE','SUSPENDED','DECOMMISSIONED','FAILED') NOT NULL DEFAULT 'PENDING',
 isolation_mode ENUM('SHARED','DEDICATED_DATABASE','DEDICATED_INFRASTRUCTURE') NOT NULL DEFAULT 'SHARED',
 default_locale VARCHAR(20) NOT NULL DEFAULT 'en-US',
 default_currency CHAR(3) NOT NULL DEFAULT 'USD',
 time_zone VARCHAR(64) NOT NULL DEFAULT 'UTC',
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
 created_by VARCHAR(255) NOT NULL, updated_by VARCHAR(255), row_version BIGINT NOT NULL DEFAULT 0,
 INDEX ix_tenant_status(status)
) ENGINE=InnoDB;
CREATE TABLE organization (
 organization_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT UNSIGNED NOT NULL,
 public_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
 parent_organization_id BIGINT UNSIGNED, organization_code VARCHAR(64) NOT NULL, organization_name VARCHAR(200) NOT NULL,
 organization_type ENUM('ENTERPRISE','LEGAL_ENTITY','DIVISION') NOT NULL,
 status ENUM('ACTIVE','INACTIVE') NOT NULL DEFAULT 'ACTIVE', tax_identifier VARCHAR(100), country_code CHAR(2),
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6), row_version BIGINT NOT NULL DEFAULT 0,
 UNIQUE(tenant_id,organization_id), UNIQUE(tenant_id,organization_code),
 FOREIGN KEY(tenant_id) REFERENCES tenant(tenant_id), FOREIGN KEY(tenant_id,parent_organization_id) REFERENCES organization(tenant_id,organization_id)
 -- DEVIATION from database/scm_platform_db.sql: the original
 --   CHECK(parent_organization_id IS NULL OR parent_organization_id <> organization_id)
 -- fails on MySQL 8.0.16+ with error 3818 "Check constraint cannot refer to an auto-increment column".
 -- The self-parent rule (and full cycle detection, which no CHECK can express) is enforced in OrganizationService.
) ENGINE=InnoDB;
CREATE TABLE business_unit (
 business_unit_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT UNSIGNED NOT NULL, organization_id BIGINT UNSIGNED NOT NULL,
 public_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE, unit_code VARCHAR(64) NOT NULL, unit_name VARCHAR(200) NOT NULL,
 status ENUM('ACTIVE','INACTIVE') NOT NULL DEFAULT 'ACTIVE', created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), row_version BIGINT NOT NULL DEFAULT 0,
 UNIQUE(tenant_id,business_unit_id), UNIQUE(tenant_id,organization_id,unit_code), FOREIGN KEY(tenant_id,organization_id) REFERENCES organization(tenant_id,organization_id)
) ENGINE=InnoDB;
CREATE TABLE tenant_identity_provider (
 identity_provider_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT UNSIGNED NOT NULL,
 issuer_uri VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, realm_name VARCHAR(128), provider_type ENUM('KEYCLOAK','OIDC') NOT NULL DEFAULT 'KEYCLOAK',
 expected_audience VARCHAR(255) NOT NULL, tenant_claim_name VARCHAR(128) NOT NULL DEFAULT 'tenant_id', enabled BOOLEAN NOT NULL DEFAULT TRUE,
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), row_version BIGINT NOT NULL DEFAULT 0,
 UNIQUE(tenant_id,issuer_uri,expected_audience), FOREIGN KEY(tenant_id) REFERENCES tenant(tenant_id)
) ENGINE=InnoDB;
CREATE TABLE tenant_principal (
 principal_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT UNSIGNED NOT NULL,
 issuer_uri VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, subject_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
 principal_type ENUM('USER','SERVICE','AGENT') NOT NULL, display_name VARCHAR(200), enabled BOOLEAN NOT NULL DEFAULT TRUE,
 created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE(tenant_id,principal_id), UNIQUE(tenant_id,issuer_uri,subject_id), FOREIGN KEY(tenant_id) REFERENCES tenant(tenant_id)
) ENGINE=InnoDB;
CREATE TABLE principal_organization_access (
 tenant_id BIGINT UNSIGNED NOT NULL, principal_id BIGINT UNSIGNED NOT NULL, organization_id BIGINT UNSIGNED NOT NULL,
 granted_by VARCHAR(255) NOT NULL, granted_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), expires_at DATETIME(6),
 PRIMARY KEY(tenant_id,principal_id,organization_id), FOREIGN KEY(tenant_id,principal_id) REFERENCES tenant_principal(tenant_id,principal_id), FOREIGN KEY(tenant_id,organization_id) REFERENCES organization(tenant_id,organization_id)
) ENGINE=InnoDB;
CREATE TABLE platform_module (
 module_code VARCHAR(64) PRIMARY KEY, module_name VARCHAR(150) NOT NULL, description VARCHAR(1000), enabled BOOLEAN NOT NULL DEFAULT TRUE
) ENGINE=InnoDB;
CREATE TABLE subscription_plan (
 plan_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, plan_code VARCHAR(64) NOT NULL UNIQUE, plan_name VARCHAR(150) NOT NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE
) ENGINE=InnoDB;
CREATE TABLE plan_module (
 plan_id BIGINT UNSIGNED NOT NULL, module_code VARCHAR(64) NOT NULL, limits_json JSON,
 PRIMARY KEY(plan_id,module_code), FOREIGN KEY(plan_id) REFERENCES subscription_plan(plan_id), FOREIGN KEY(module_code) REFERENCES platform_module(module_code)
) ENGINE=InnoDB;
CREATE TABLE tenant_subscription (
 subscription_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT UNSIGNED NOT NULL, plan_id BIGINT UNSIGNED NOT NULL,
 status ENUM('TRIAL','ACTIVE','EXPIRED','CANCELLED') NOT NULL, starts_at DATETIME(6) NOT NULL, ends_at DATETIME(6), external_contract_ref VARCHAR(128), row_version BIGINT NOT NULL DEFAULT 0,
 FOREIGN KEY(tenant_id) REFERENCES tenant(tenant_id), FOREIGN KEY(plan_id) REFERENCES subscription_plan(plan_id), CHECK(ends_at IS NULL OR ends_at > starts_at), INDEX(tenant_id,status,starts_at)
) ENGINE=InnoDB;
CREATE TABLE tenant_entitlement (
 tenant_id BIGINT UNSIGNED NOT NULL, module_code VARCHAR(64) NOT NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE, valid_from DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), valid_until DATETIME(6), limits_json JSON, row_version BIGINT NOT NULL DEFAULT 0,
 PRIMARY KEY(tenant_id,module_code), FOREIGN KEY(tenant_id) REFERENCES tenant(tenant_id), FOREIGN KEY(module_code) REFERENCES platform_module(module_code), CHECK(valid_until IS NULL OR valid_until > valid_from)
) ENGINE=InnoDB;
CREATE TABLE tenant_configuration (
 tenant_id BIGINT UNSIGNED NOT NULL, configuration_key VARCHAR(128) NOT NULL, configuration_value JSON NOT NULL, description VARCHAR(500), updated_by VARCHAR(255) NOT NULL,
 updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6), row_version BIGINT NOT NULL DEFAULT 0,
 PRIMARY KEY(tenant_id,configuration_key), FOREIGN KEY(tenant_id) REFERENCES tenant(tenant_id)
) ENGINE=InnoDB;
CREATE TABLE tenant_feature_flag (
 tenant_id BIGINT UNSIGNED NOT NULL, feature_code VARCHAR(128) NOT NULL, enabled BOOLEAN NOT NULL DEFAULT FALSE, configuration JSON, row_version BIGINT NOT NULL DEFAULT 0,
 PRIMARY KEY(tenant_id,feature_code), FOREIGN KEY(tenant_id) REFERENCES tenant(tenant_id)
) ENGINE=InnoDB;
CREATE TABLE tenant_database_registry (
 placement_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT UNSIGNED NOT NULL, service_code VARCHAR(64) NOT NULL,
 database_host VARCHAR(255) NOT NULL, database_name VARCHAR(64) NOT NULL, credential_secret_ref VARCHAR(512) NOT NULL, region_code VARCHAR(64), status ENUM('PENDING','ACTIVE','RETIRED') NOT NULL DEFAULT 'PENDING',
 UNIQUE(tenant_id,service_code), FOREIGN KEY(tenant_id) REFERENCES tenant(tenant_id)
) ENGINE=InnoDB;
CREATE TABLE tenant_provisioning_job (
 job_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT UNSIGNED NOT NULL, request_id CHAR(36) NOT NULL UNIQUE,
 operation ENUM('PROVISION','SUSPEND','RESUME','DECOMMISSION') NOT NULL, status ENUM('PENDING','RUNNING','SUCCEEDED','FAILED','CANCELLED') NOT NULL DEFAULT 'PENDING',
 requested_by VARCHAR(255) NOT NULL, requested_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), started_at DATETIME(6), completed_at DATETIME(6), error_summary VARCHAR(1000), row_version BIGINT NOT NULL DEFAULT 0,
 FOREIGN KEY(tenant_id) REFERENCES tenant(tenant_id), INDEX(status,requested_at)
) ENGINE=InnoDB;
CREATE TABLE tenant_provisioning_step (
 step_id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY, job_id BIGINT UNSIGNED NOT NULL, step_code VARCHAR(64) NOT NULL, sequence_no INT UNSIGNED NOT NULL,
 status ENUM('PENDING','RUNNING','SUCCEEDED','FAILED','SKIPPED') NOT NULL DEFAULT 'PENDING', attempt_count INT UNSIGNED NOT NULL DEFAULT 0, started_at DATETIME(6), completed_at DATETIME(6), error_summary VARCHAR(1000),
 UNIQUE(job_id,step_code), UNIQUE(job_id,sequence_no), FOREIGN KEY(job_id) REFERENCES tenant_provisioning_job(job_id)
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
