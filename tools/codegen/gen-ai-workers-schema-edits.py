#!/usr/bin/env python3
"""Schema edits for the databases of ai-workers: scm_ai_inventory_db (Kai), scm_ai_procurement_db (Riley),
scm_ai_fulfillment_db (Morgan) and scm_ai_wave_db (Quinn).

The case tables are the same in all. What the supplied scripts need for the design the user approved (find count differences and mismatches with
other systems, open one case each, let Kai judge it, a person decides, follow it to the result):

  agent_objective   what the worker watches: switched on or off, how often, how many tasks a day, the smallest difference,
                    from which moment on, and when it last looked. The numeric references to an agent version, a facility
                    and a policy become optional (those services publish codes and UUIDs, not their row ids).
  agent_case        its own statuses, the subject (one case per difference, ever), an open_key (one open case per stock
                    another system disagrees about), title, units, place, the latest facts, attempts, and why it waits.
  case_observation  what the source said at a moment (content JSON, kept as received). A later line about a stock that
                    already has an open case is recorded here, so it does not open a second one.
  case_evidence     what the AI employee looked at in a run: tool, question and answer, in order.
  analysis_run      the agent-runtime run by UUID, the attempt, the task as sent and its idempotency key.
  recommendation    decision advised and the reasons in full; confidence is optional (the AI gives reasons, not a number).
  action_proposal   the approval request, its decision, by whom, and what it created.
  business_outcome  belongs to the case; dispatch_id optional (the approval inbox carries actions out, not this service).
  case_history      a note per step.
Riley's database also gets:
  reorder_level     NEW: what a buyer enters per item and warehouse, reorder point and target level in base units, and the
                    stock position the last look found.
  purchase_need     one shortage of a level, from the look that found it until stock and orders cover it again. It has a number of
                    its own because the same item runs short again and again, and each time is one case.
Morgan's database also gets:
  order_shortage    NEW: one shortage of a sales order, from the look that found it until something changed after its case. It has a
                    number of its own because an order can run short again, and each time is one case.
Quinn's database also gets:
  wave_need         NEW: orders of one warehouse that wait to go to picking, from the look that found them until something changed after
                    their case. It has a number of its own because a warehouse has waiting orders again and again.
wave_observation, wave_issue, capacity_observation, wave_simulation, wave_option, wave_recommendation and wave_outcome stay as
supplied and are not used yet: what Quinn looked at is kept word for word in case_evidence.
order_observation, sla_risk, sourcing_option and the tables after them stay as supplied and are not used yet.
supplier_offer, purchase_option, po_risk, expedite_option, purchase_recommendation and po_outcome stay as supplied and are not
used yet: what Riley compared is kept word for word in case_evidence.

Edits the files in database/ in place, once: a file that has the edits already is left alone. Standard library only.

    python3 tools/codegen/gen-ai-workers-schema-edits.py
"""
import os, re

P = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/database/'


def edit(s, t, cols=None, after=None, keys=(), drop=()):
    m = re.search(r'CREATE TABLE `?%s`? \(.*?\n\) ENGINE=InnoDB;' % t, s, re.S)
    assert m, t
    b = m.group(0)
    for name, d in (cols or {}).items():
        b, n = re.subn(r'\n  `%s` [^\n]*?,\n' % name, lambda _: '\n  `%s` %s,\n' % (name, d), b, count=1)
        assert n == 1, (t, name)
    for name, lines in (after or {}).items():
        b, n = re.subn(r'(\n  `%s` [^\n]*?,\n)' % name, lambda x: x.group(1) + ''.join('  %s,\n' % l for l in lines), b, count=1)
        assert n == 1, (t, name)
    for d in drop:
        assert b.count(d) == 1, (t, d)
        b = b.replace(d, '')
    for k in keys:
        b = b.replace('\n) ENGINE=InnoDB;', ',\n  %s\n) ENGINE=InnoDB;' % k)
    return s[:m.start()] + b + s[m.end():]



def cases(s):
    """The case tables, the same for every worker."""
    REF = 'BIGINT UNSIGNED NULL'
    s = edit(s, 'agent_objective',
             {'agent_version_ref': REF, 'facility_ref': REF, 'policy_version_ref': REF, 'effective_until': 'DATETIME(6) NULL'},
             {'objective_code': ['`agent_code` VARCHAR(64) NOT NULL', '`automatic` BOOLEAN NOT NULL DEFAULT FALSE',
                                 '`interval_minutes` SMALLINT UNSIGNED NOT NULL DEFAULT 30', '`daily_task_limit` SMALLINT UNSIGNED NOT NULL DEFAULT 10',
                                 '`min_units` DECIMAL(19,6) NOT NULL DEFAULT 1', '`watch_from` DATETIME(6) NOT NULL', '`next_look_at` DATETIME(6) NULL',
                                 '`last_look_at` DATETIME(6) NULL', '`last_look_ok` BOOLEAN NULL', '`last_look_note` VARCHAR(1000) NULL']},
             ['UNIQUE KEY uq_objective_code (tenant_id, `objective_code`)', 'CHECK (interval_minutes BETWEEN 5 AND 1440)',
              'CHECK (daily_task_limit BETWEEN 1 AND 100)', 'CHECK (min_units >= 0)'])
    s = edit(s, 'agent_case',
             {'orchestration_run_ref': REF,
              'case_status': "ENUM('OPEN','AI_WORKING','WAITING_DECISION','CARRYING_OUT','NEEDS_ATTENTION','CLOSED') NOT NULL"},
             {'subject_ref': ['`open_key` VARCHAR(255) NULL', '`title` VARCHAR(300) NOT NULL', '`units` DECIMAL(19,6) NOT NULL', '`uom` VARCHAR(32) NULL',
                              '`facility_code` VARCHAR(64) NULL', '`item_code` VARCHAR(100) NULL', '`location_code` VARCHAR(64) NULL',
                              '`source_number` VARCHAR(64) NULL', '`facts` JSON NOT NULL'],
              'case_status': ['`waiting_for` VARCHAR(500) NULL', '`attempts` SMALLINT UNSIGNED NOT NULL DEFAULT 0', '`asked_by` VARCHAR(255) NULL', '`next_check_at` DATETIME(6) NULL'],
              'opened_at': ['`closed_at` DATETIME(6) NULL']},
             ['UNIQUE KEY uq_case_subject (tenant_id, `subject_type`, `subject_ref`)', 'UNIQUE KEY uq_case_open_key (tenant_id, `open_key`)',
              'KEY ix_case_due (`case_status`, `next_check_at`)', 'KEY ix_case_opened (tenant_id, `opened_at`)'])
    s = edit(s, 'case_observation', None, {'source_entity_ref': ['`source_entity_type` VARCHAR(64) NOT NULL'], 'evidence_hash': ['`content` JSON NOT NULL']},
             ['KEY ix_observation_source (tenant_id, `source_entity_type`, `source_entity_ref`)'])
    s = edit(s, 'case_evidence', {'observation_id': REF},
             {'observation_id': ['`analysis_id` BIGINT UNSIGNED NULL', '`sequence_no` INT UNSIGNED NOT NULL'],
              'content_hash': ['`question` JSON NULL', '`answer` MEDIUMTEXT NULL', '`is_error` BOOLEAN NOT NULL DEFAULT FALSE', '`seen_at` DATETIME(6) NOT NULL']},
             ['FOREIGN KEY (tenant_id, `analysis_id`) REFERENCES `analysis_run` (tenant_id, id)', 'UNIQUE KEY uq_evidence (tenant_id, `analysis_id`, `sequence_no`)'])
    s = edit(s, 'analysis_run', {'run_ref': 'BINARY(16) NULL', 'model_request_ref': REF},
             {'run_ref': ['`attempt` SMALLINT UNSIGNED NOT NULL', '`request_key` VARCHAR(128) NOT NULL', '`task` MEDIUMTEXT NOT NULL',
                          '`run_status` VARCHAR(32) NOT NULL', '`asked_by` VARCHAR(255) NOT NULL', '`answer` MEDIUMTEXT NULL', '`error_code` VARCHAR(100) NULL',
                          '`error_message` VARCHAR(1000) NULL', '`input_tokens` BIGINT UNSIGNED NOT NULL DEFAULT 0',
                          '`output_tokens` BIGINT UNSIGNED NOT NULL DEFAULT 0', '`last_event_seq` INT UNSIGNED NOT NULL DEFAULT 0']},
             ['UNIQUE KEY uq_analysis_attempt (tenant_id, `case_id`, `attempt`)', 'KEY ix_analysis_started (tenant_id, `started_at`)'])
    # case_evidence names analysis_run, which the supplied script creates after it: put analysis_run first
    m = re.search(r'CREATE TABLE `analysis_run` \(.*?\n\) ENGINE=InnoDB;\n+', s, re.S)
    s = s[:m.start()] + s[m.end():]
    i = s.index('CREATE TABLE `case_evidence`')
    s = s[:i] + m.group(0) + s[i:]
    s = edit(s, 'recommendation', {'summary': 'VARCHAR(1000) NOT NULL', 'confidence': 'DECIMAL(9,6) NULL', 'valid_until': 'DATETIME(6) NULL'},
             {'summary': ['`rationale` TEXT NULL']})
    s = edit(s, 'action_proposal', {'tool_version_ref': REF, 'expected_source_version': REF, 'expires_at': 'DATETIME(6) NULL'},
             {'target_service': ['`command_type` VARCHAR(100) NOT NULL', '`tool_name` VARCHAR(100) NOT NULL'],
              'parameters_ref': ['`parameters` JSON NOT NULL', '`approval_uuid` BINARY(16) NULL', '`inbox_url` VARCHAR(512) NULL', '`decision` VARCHAR(32) NULL',
                                 '`decided_by` VARCHAR(255) NULL', '`decided_at` DATETIME(6) NULL', '`decision_note` VARCHAR(1000) NULL',
                                 '`result_ref` VARCHAR(512) NULL']})
    s = edit(s, 'business_outcome', {'dispatch_id': REF, 'target_entity_ref': REF, 'target_version': REF},
             {'dispatch_id': ['`case_id` BIGINT UNSIGNED NOT NULL'], 'outcome_code': ['`details` VARCHAR(1000) NOT NULL', '`source_ref` VARCHAR(512) NULL']},
             ['FOREIGN KEY (tenant_id, `case_id`) REFERENCES `agent_case` (tenant_id, id)'])
    s = edit(s, 'case_history', None, {'actor_subject': ['`note` VARCHAR(1000) NULL']})
    s = edit(s, 'case_resolution', None, {'resolution_ref': ['`note` VARCHAR(1000) NULL', '`resolved_by` VARCHAR(255) NOT NULL']})
    s = edit(s, 'case_exception', {'details_ref': 'VARCHAR(1000) NOT NULL'})
    return s


def procurement(s):
    REF = 'BIGINT UNSIGNED NULL'
    s = edit(s, 'purchase_need', {'facility_ref': REF, 'item_ref': REF, 'supplier_ref': REF, 'required_date': 'DATE NULL', 'uom': 'VARCHAR(64) NULL', 'source_need_ref': REF},
             {'source_need_ref': ['`level_id` BIGINT UNSIGNED NOT NULL', '`open_key` BIGINT UNSIGNED NULL', '`found_at` DATETIME(6) NOT NULL',
                                  '`ended_at` DATETIME(6) NULL', '`end_reason` VARCHAR(64) NULL']},
             ['FOREIGN KEY (tenant_id, `level_id`) REFERENCES `reorder_level` (tenant_id, id)', 'UNIQUE KEY uq_need_open (tenant_id, `open_key`)'])
    m = re.search(r'CREATE TABLE `purchase_need` \(', s)
    level = """CREATE TABLE `reorder_level` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `level_uuid` BINARY(16) NOT NULL,
  `facility_code` VARCHAR(64) NOT NULL,
  `item_code` VARCHAR(100) NOT NULL,
  `reorder_point` DECIMAL(19,6) NOT NULL,
  `target_level` DECIMAL(19,6) NOT NULL,
  `note` VARCHAR(500) NULL,
  `changed_at` DATETIME(6) NOT NULL,
  `position` JSON NULL,
  `checked_at` DATETIME(6) NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  UNIQUE KEY uq_level_uuid (tenant_id, `level_uuid`),
  UNIQUE KEY uq_level_item (tenant_id, `facility_code`, `item_code`),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  CHECK (reorder_point >= 0),
  CHECK (target_level > reorder_point)
) ENGINE=InnoDB;

"""
    return s[:m.start()] + level + s[m.start():]


def fulfillment(s):
    return s.rstrip('\n') + """

CREATE TABLE `order_shortage` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `order_number` VARCHAR(100) NOT NULL,
  `open_key` VARCHAR(100) NULL,
  `short_qty` DECIMAL(19,6) NOT NULL,
  `found_at` DATETIME(6) NOT NULL,
  `ended_at` DATETIME(6) NULL,
  `end_reason` VARCHAR(64) NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  UNIQUE KEY uq_shortage_open (tenant_id, `open_key`),
  KEY ix_shortage_order (tenant_id, `order_number`),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  CHECK (short_qty > 0)
) ENGINE=InnoDB;
"""



def wave(s):
    return s.rstrip('\n') + """

CREATE TABLE `wave_need` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `facility_code` VARCHAR(64) NOT NULL,
  `open_key` VARCHAR(64) NULL,
  `order_count` INT UNSIGNED NOT NULL,
  `found_at` DATETIME(6) NOT NULL,
  `ended_at` DATETIME(6) NULL,
  `end_reason` VARCHAR(64) NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  UNIQUE KEY uq_wave_need_open (tenant_id, `open_key`),
  KEY ix_wave_need_facility (tenant_id, `facility_code`),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  CHECK (order_count > 0)
) ENGINE=InnoDB;
"""


for db, who, more in (('scm_ai_inventory_db', 'inventory controller', None), ('scm_ai_procurement_db', 'buyer', procurement),
                      ('scm_ai_fulfillment_db', 'order desk', fulfillment), ('scm_ai_wave_db', 'wave planner', wave)):
    s = open(P + db + '.sql').read()
    if 'uq_case_subject' in s:
        print(db, 'already edited')
        continue
    s = cases('-- Edited for ai-workers (tools/codegen/gen-ai-workers-schema-edits.py): cases of the AI %s.\n' % who + s)
    if more:
        s = more(s)
    open(P + db + '.sql', 'w').write(s)
    print(db, 'edited')
