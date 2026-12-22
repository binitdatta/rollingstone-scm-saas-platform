#!/usr/bin/env python3
"""Schema edits for agent-runtime (2026-12-22).

What the supplied scm_ai_agent_registry_db and scm_ai_orchestration_db need for the runtime the user chose: AI employees
(Keycloak client identities) that take a task from a person, think with Claude through llm-gateway, act through
mcp-gateway tools, wait for a person's decision in approval-inbox, ask a colleague agent for help, and report back.
The agent loop is a LangGraph graph whose checkpoints are kept in MySQL, so a run that waits for an approval survives
restarts and resumes where it stopped.

scm_ai_agent_registry_db
  agent_limit       the supplied CHECK (... AND `max_parallel_runs`>0 U:`version_id`) is not valid SQL: it becomes the
                    CHECK without the note and UNIQUE KEY (tenant_id, version_id), which is what "U:" meant.
  agent_tool_grant  the MCP server and tool a grant names (the gateway's tool version id is not known here, so
                    tool_version_ref becomes optional), one grant per tool and version.
  identity_binding  the supplied UNIQUE KEY (tenant_id, issuer, subject, client_id) is 3532 bytes in utf8mb4, more than
                    InnoDB's 3072: issuer (a URL) becomes ASCII, which makes the key 1996 bytes.

scm_ai_orchestration_db
  agent_run         who the run is for (agent code and Keycloak client), the task's title, the run that asked for it (a
                    colleague request), when it ended, its answer in short, the error, tokens used, correlation id.
  model_call        one row per Claude call: llm-gateway's request id, the model that answered, stop reason, tokens,
                    latency. Prompts are not stored here; the run's timeline holds what the person may read.
  tool_call         the MCP server and tool, Claude's tool_use id, whether it failed, the proposal it made, latency.
  approval_wait     the proposal it waits for and how it ended (decision, by whom, the result in the target service).
  run_signal        what the signal carries (an approval decision, a colleague's answer, a cancel) and when it was used.
  run_event (new)   the run's timeline, as the live view shows it: the task, Claude's reasoning summary and replies,
                    each tool call and its result, waits, decisions, the final answer. Append-only.
  graph_checkpoint, graph_blob, graph_write (new)
                    LangGraph's checkpoints, channel values per version and pending writes (agent_runtime/checkpoint.py). run_checkpoint indexes
                    them per run (state_ref = graph_checkpoint:<id>, content_hash, fence token of the worker).

Edits both files in place. Run once, on the schema as supplied: it asserts on the text it changes and does nothing when
it finds its own edits. Python standard library only.

    python3 tools/codegen/gen-agent-runtime-schema-edits.py
"""
import os, re

D = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/database/'
MARK = '-- agent-runtime schema edits (2026-12-22) applied.'


def block(s, t):
    m = re.search(r'CREATE TABLE `?%s`? \(.*?\n\) ENGINE=InnoDB;' % t, s, re.S)
    assert m, t
    return m


def col(s, t, name, newdef):
    m = block(s, t); b = m.group(0)
    b2, n = re.subn(r'\n  `%s` [^\n]*?,\n' % name, '\n  `%s` %s,\n' % (name, newdef), b, count=1)
    assert n == 1, (t, name)
    return s[:m.start()] + b2 + s[m.end():]


def add_after(s, t, after, lines):
    m = block(s, t); b = m.group(0)
    b2, n = re.subn(r'(\n  `%s` [^\n]*?,\n)' % after, lambda x: x.group(1) + ''.join('  %s,\n' % l for l in lines), b, count=1)
    assert n == 1, (t, after)
    return s[:m.start()] + b2 + s[m.end():]


def replace_in(s, t, old, new):
    m = block(s, t); b = m.group(0)
    assert b.count(old) == 1, (t, old)
    return s[:m.start()] + b.replace(old, new) + s[m.end():]


def add_key(s, t, key):
    m = block(s, t); b = m.group(0)
    return s[:m.start()] + b.replace('\n) ENGINE=InnoDB;', ',\n  %s\n) ENGINE=InnoDB;' % key) + s[m.end():]


def add_table_after(s, t, ddl):
    m = block(s, t)
    return s[:m.end()] + '\n\n' + ddl.strip() + s[m.end():]


def mark(s):
    lines = s.split('\n')
    lines.insert(3, MARK)
    return '\n'.join(lines)


NEW_TABLES = """
-- The run's timeline (agent-runtime): what the live view shows, in order. Append-only.
CREATE TABLE `run_event` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `run_id` BIGINT UNSIGNED NOT NULL,
  `sequence_no` INT UNSIGNED NOT NULL,
  `event_kind` VARCHAR(32) NOT NULL,
  `title` VARCHAR(300) NOT NULL,
  `detail` JSON NULL,
  `occurred_at` DATETIME(6) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `run_id`) REFERENCES `agent_run` (tenant_id, id),
  UNIQUE KEY (tenant_id, `run_id`, `sequence_no`)
) ENGINE=InnoDB;

-- LangGraph checkpoints of a run (agent-runtime/checkpoint.py): thread_id is the run's UUID. Serialized by LangGraph's
-- own serializer (type + bytes). run_checkpoint indexes them.
CREATE TABLE `graph_checkpoint` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `thread_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `checkpoint_ns` VARCHAR(255) NOT NULL DEFAULT '',
  `checkpoint_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `parent_checkpoint_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  `checkpoint_type` VARCHAR(32) NOT NULL,
  `checkpoint_data` LONGBLOB NOT NULL,
  `metadata_type` VARCHAR(32) NOT NULL,
  `metadata_data` LONGBLOB NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`thread_id`, `checkpoint_ns`, `checkpoint_id`),
  KEY ix_tenant_thread (tenant_id, `thread_id`),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id)
) ENGINE=InnoDB;

CREATE TABLE `graph_blob` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `thread_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `checkpoint_ns` VARCHAR(255) NOT NULL DEFAULT '',
  `channel` VARCHAR(255) NOT NULL,
  `channel_version` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `value_type` VARCHAR(32) NOT NULL,
  `value_data` LONGBLOB NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`thread_id`, `checkpoint_ns`, `channel`, `channel_version`),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id)
) ENGINE=InnoDB;

CREATE TABLE `graph_write` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `thread_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `checkpoint_ns` VARCHAR(255) NOT NULL DEFAULT '',
  `checkpoint_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `task_id` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `write_idx` INT NOT NULL,
  `channel` VARCHAR(255) NOT NULL,
  `value_type` VARCHAR(32) NOT NULL,
  `value_data` LONGBLOB NOT NULL,
  `task_path` VARCHAR(255) NOT NULL DEFAULT '',
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (`thread_id`, `checkpoint_ns`, `checkpoint_id`, `task_id`, `write_idx`),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id)
) ENGINE=InnoDB;
"""

# ------------------------------------------------------------------------------------------------ registry
p = D + 'scm_ai_agent_registry_db.sql'
s = open(p).read()
if MARK in s:
    print('scm_ai_agent_registry_db: already edited')
else:
    s = replace_in(s, 'agent_limit', 'CHECK (`max_steps`>0 AND `max_runtime_seconds`>0 AND `max_parallel_runs`>0 U:`version_id`)',
                   'CHECK (`max_steps`>0 AND `max_runtime_seconds`>0 AND `max_parallel_runs`>0),\n  UNIQUE KEY (tenant_id, `version_id`)')
    s = col(s, 'agent_tool_grant', 'tool_version_ref', 'BIGINT UNSIGNED NULL')
    s = col(s, 'identity_binding', 'issuer', 'VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL')
    s = add_after(s, 'agent_tool_grant', 'version_id', ['`mcp_server` VARCHAR(64) NOT NULL', '`tool_name` VARCHAR(100) NOT NULL'])
    s = add_key(s, 'agent_tool_grant', 'UNIQUE KEY uq_version_tool (tenant_id, `version_id`, `mcp_server`, `tool_name`)')
    open(p, 'w').write(mark(s))
    print('scm_ai_agent_registry_db: edited')

# ------------------------------------------------------------------------------------------------ orchestration
p = D + 'scm_ai_orchestration_db.sql'
s = open(p).read()
if MARK in s:
    print('scm_ai_orchestration_db: already edited')
else:
    s = add_after(s, 'agent_run', 'identity_ref', ['`agent_code` VARCHAR(100) NOT NULL', '`agent_client_id` VARCHAR(255) NOT NULL',
                                                   '`task_title` VARCHAR(200) NOT NULL', '`parent_run_id` BIGINT UNSIGNED NULL'])
    s = add_after(s, 'agent_run', 'deadline_at', ['`ended_at` DATETIME(6) NULL', '`summary` VARCHAR(2000) NULL',
                                                  '`error_code` VARCHAR(100) NULL', '`error_message` VARCHAR(1000) NULL',
                                                  '`input_tokens` BIGINT UNSIGNED NOT NULL DEFAULT 0',
                                                  '`output_tokens` BIGINT UNSIGNED NOT NULL DEFAULT 0',
                                                  '`correlation_id` VARCHAR(64) NOT NULL'])
    s = add_key(s, 'agent_run', 'KEY ix_parent (tenant_id, `parent_run_id`)')
    s = add_key(s, 'agent_run', 'KEY ix_agent_started (tenant_id, `agent_code`, `started_at`)')

    s = add_after(s, 'model_call', 'status', ['`llm_request_id` VARCHAR(64) NULL', '`model` VARCHAR(100) NULL',
                                              '`stop_reason` VARCHAR(64) NULL', '`input_tokens` INT UNSIGNED NOT NULL DEFAULT 0',
                                              '`output_tokens` INT UNSIGNED NOT NULL DEFAULT 0', '`http_status` SMALLINT UNSIGNED NULL',
                                              '`error_code` VARCHAR(100) NULL', '`started_at` DATETIME(6) NOT NULL',
                                              '`ended_at` DATETIME(6) NULL', '`latency_ms` INT UNSIGNED NULL'])

    s = add_after(s, 'tool_call', 'status', ['`mcp_server` VARCHAR(64) NOT NULL', '`tool_name` VARCHAR(100) NOT NULL',
                                             '`tool_use_id` VARCHAR(64) NOT NULL', '`is_error` BOOLEAN NOT NULL DEFAULT FALSE',
                                             '`proposal_uuid` BINARY(16) NULL', '`started_at` DATETIME(6) NOT NULL',
                                             '`ended_at` DATETIME(6) NULL', '`latency_ms` INT UNSIGNED NULL'])
    s = add_key(s, 'tool_call', 'KEY ix_proposal (tenant_id, `proposal_uuid`)')

    s = add_after(s, 'approval_wait', 'status', ['`proposal_uuid` BINARY(16) NOT NULL', '`decision` VARCHAR(64) NULL',
                                                 '`decided_at` DATETIME(6) NULL', '`decided_by` VARCHAR(255) NULL',
                                                 '`result_ref` VARCHAR(512) NULL', '`note` VARCHAR(1000) NULL'])
    s = add_key(s, 'approval_wait', 'KEY ix_proposal (tenant_id, `proposal_uuid`)')

    s = add_after(s, 'run_signal', 'received_at', ['`payload` JSON NULL', '`consumed_at` DATETIME(6) NULL'])
    s = add_key(s, 'run_signal', 'KEY ix_open (tenant_id, `run_id`, `consumed_at`)')

    s = add_table_after(s, 'run_metric', NEW_TABLES)
    open(p, 'w').write(mark(s))
    print('scm_ai_orchestration_db: edited')
