#!/usr/bin/env python3
"""Schema edits for ai-workers' first worker, Kai the AI inventory controller (2026-12-29).

What the supplied scm_ai_inventory_db needs for the design the user approved (find count differences and mismatches with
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

Edits database/scm_ai_inventory_db.sql in place, once: it does nothing when it finds its own edits. Standard library only.

    python3 tools/codegen/gen-ai-workers-schema-edits.py
"""
import os, re

P = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/database/scm_ai_inventory_db.sql'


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


s = open(P).read()
if 'uq_case_subject' in s:
    print('already edited')
    raise SystemExit(0)
s = '-- Edited 2026-12-29 for ai-workers (tools/codegen/gen-ai-workers-schema-edits.py): cases of the AI inventory controller.\n' + s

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
open(P, 'w').write(s)
print('edited')
