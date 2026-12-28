-- Rollingstone SCM SaaS | scm_ai_agent_registry_db
-- Schedules of the AI employees (2026-12-28). No destructive statements.
--
-- The supplied agent_schedule names only a deployment and an external scheduler's job. The runtime is its own scheduler
-- (agent_runtime/schedules.py), so a schedule now says what it runs and when, in the simple terms a governor picks in the
-- UI (every N minutes, hourly at minute M, daily or on weekdays at HH:MM, in a time zone), and keeps where it stands:
-- the next time it is due and what happened the last time.
--
--   agent_id            the employee. A schedule outlives versions: deployment_id follows the active deployment
--                       (catalog._deploy moves it), so the supplied foreign key stays true.
--   scheduler_job_ref   the schedule's number within its employee (1, 2, ...), which keeps the supplied unique key.
--   enabled             only an AI governance admin switches it on; seeded schedules are off.
--   next_run_at         UTC; NULL while switched off or archived.
--
-- agent_schedule_fire (new) is the schedule's own history, append-only: one row per due time, whatever happened (the run
-- started, skipped because the employee was paused or the previous run was still going, missed while the runtime was
-- down, or failed to start). Its unique key on the due time makes each due time fire at most once, however many runtime
-- instances look at it.

ALTER TABLE agent_schedule
  ADD COLUMN `agent_id` BIGINT UNSIGNED NOT NULL AFTER `id`,
  ADD COLUMN `schedule_name` VARCHAR(100) NOT NULL AFTER `scheduler_job_ref`,
  ADD COLUMN `task_text` VARCHAR(4000) NOT NULL AFTER `schedule_name`,
  ADD COLUMN `frequency` ENUM('EVERY_N_MINUTES','HOURLY','DAILY','WEEKDAYS') NOT NULL AFTER `task_text`,
  ADD COLUMN `interval_minutes` SMALLINT UNSIGNED NULL AFTER `frequency`,
  ADD COLUMN `at_minute` TINYINT UNSIGNED NULL AFTER `interval_minutes`,
  ADD COLUMN `at_time` TIME NULL AFTER `at_minute`,
  ADD COLUMN `time_zone` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL AFTER `at_time`,
  ADD COLUMN `next_run_at` DATETIME(6) NULL AFTER `enabled`,
  ADD COLUMN `last_due_at` DATETIME(6) NULL AFTER `next_run_at`,
  ADD COLUMN `last_outcome` VARCHAR(32) NULL AFTER `last_due_at`,
  ADD COLUMN `last_run_uuid` BINARY(16) NULL AFTER `last_outcome`,
  ADD COLUMN `started_count` INT UNSIGNED NOT NULL DEFAULT 0 AFTER `last_run_uuid`,
  ADD COLUMN `skipped_count` INT UNSIGNED NOT NULL DEFAULT 0 AFTER `started_count`,
  ADD CONSTRAINT fk_agent_schedule_agent FOREIGN KEY (tenant_id, `agent_id`) REFERENCES `agent_definition` (tenant_id, id),
  ADD UNIQUE KEY uq_agent_schedule_name (tenant_id, `agent_id`, `schedule_name`),
  ADD KEY ix_agent_schedule_due (`enabled`, `next_run_at`),
  ADD CONSTRAINT ck_agent_schedule_when CHECK (
    (`frequency` = 'EVERY_N_MINUTES' AND `interval_minutes` BETWEEN 5 AND 1440 AND `at_minute` IS NULL AND `at_time` IS NULL)
    OR (`frequency` = 'HOURLY' AND `at_minute` BETWEEN 0 AND 59 AND `interval_minutes` IS NULL AND `at_time` IS NULL)
    OR (`frequency` IN ('DAILY','WEEKDAYS') AND `at_time` IS NOT NULL AND `interval_minutes` IS NULL AND `at_minute` IS NULL)),
  ADD CONSTRAINT ck_agent_schedule_next CHECK (`enabled` OR `next_run_at` IS NULL);

CREATE TABLE `agent_schedule_fire` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `schedule_id` BIGINT UNSIGNED NOT NULL,
  `due_at` DATETIME(6) NOT NULL,
  `fired_at` DATETIME(6) NOT NULL,
  `fire_kind` ENUM('SCHEDULED','RUN_NOW') NOT NULL,
  `outcome` ENUM('STARTED','SKIPPED_PAUSED','SKIPPED_STILL_RUNNING','MISSED','FAILED') NOT NULL,
  `run_uuid` BINARY(16) NULL,
  `detail` VARCHAR(500) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `schedule_id`) REFERENCES `agent_schedule` (tenant_id, id),
  UNIQUE KEY uq_schedule_due (tenant_id, `schedule_id`, `due_at`, `fire_kind`),
  KEY ix_schedule_fired (tenant_id, `schedule_id`, `fired_at`),
  CHECK ((`outcome` = 'STARTED') = (`run_uuid` IS NOT NULL))
) ENGINE=InnoDB;

CREATE TRIGGER agent_schedule_fire_no_update BEFORE UPDATE ON agent_schedule_fire FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'agent_schedule_fire is append-only: what a schedule did is fixed once written';
CREATE TRIGGER agent_schedule_fire_no_delete BEFORE DELETE ON agent_schedule_fire FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'agent_schedule_fire is append-only: what a schedule did is fixed once written';
