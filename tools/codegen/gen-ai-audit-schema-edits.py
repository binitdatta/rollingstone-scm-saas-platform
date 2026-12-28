#!/usr/bin/env python3
"""Schema edits for ai-audit (2026-12-28).

What the supplied scm_ai_audit_db needs for the AI audit the user chose (evidence read from the AI events that
agent-runtime, llm-gateway, mcp-gateway and approval-inbox already publish to scm.audit.events.v1, grouped by run, and
a per-tenant hash chain with daily anchors and a Verify button):

  execution_trace   one per AI run (run_uuid = the agent run): the employee (client id and code), the task title, the last
                    run status, when it ended, and running totals (events, model calls, tool calls, denials, approvals,
                    effects, tokens, cost). The audit events do not carry the agent version or the person who started the
                    run, so agent_version_ref and initiator_hash become optional (initiator_hash is filled from the
                    run's first event when it names a person).
  trace_span        the service the span belongs to and a short detail.
  audit_event       what the envelope said, as columns (category, action, outcome, severity, reason, actor, resource,
                    correlation id, span) and the redacted envelope itself (evidence JSON). content_hash is the SHA-256
                    of the canonical evidence, recomputed when the chain is verified.
  model_event       provider, model, cost, stop reason, prompt and response hashes; model_version_ref optional.
  tool_event        tool name, effect, duration; tool_version_ref and argument_hash optional (not in the envelope).
  policy_event      which policy decided (e.g. mcp-grant:inventory.list_stock_balances or the llm budget), the reason,
                    and what was refused; policy_version_ref optional.
  approval_event    the proposal, the action type and summary; action_hash optional (not in the envelope).
  business_effect   the action type, the approval and the summary.
  audit_chain       the chain's head (sequence and hash), moved with each entry.
  integrity_check   what was checked (kind, entries, head) and how it ended (issues, duration).
  integrity_issue   what is wrong, in words.

Edits database/scm_ai_audit_db.sql in place. Run once, on the schema as supplied: it asserts on the text it changes and
does nothing when it finds its own edits. Python standard library only.

    python3 tools/codegen/gen-ai-audit-schema-edits.py
"""
import os, re

P = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/database/scm_ai_audit_db.sql'


def block(s, t):
    m = re.search(r'CREATE TABLE `?%s`? \(.*?\n\) ENGINE=InnoDB;' % t, s, re.S)
    assert m, t
    return m


def col(s, t, name, newdef):
    """Replace a column's definition."""
    m = block(s, t); b = m.group(0)
    b2, n = re.subn(r'\n  `%s` [^\n]*?,\n' % name, '\n  `%s` %s,\n' % (name, newdef), b, count=1)
    assert n == 1, (t, name)
    return s[:m.start()] + b2 + s[m.end():]


def add_after(s, t, after, lines):
    """Insert column lines after the column `after`."""
    m = block(s, t); b = m.group(0)
    b2, n = re.subn(r'(\n  `%s` [^\n]*?,\n)' % after, lambda x: x.group(1) + ''.join('  %s,\n' % l for l in lines), b, count=1)
    assert n == 1, (t, after)
    return s[:m.start()] + b2 + s[m.end():]


def add_key(s, t, key):
    m = block(s, t); b = m.group(0)
    b2 = b.replace('\n) ENGINE=InnoDB;', ',\n  %s\n) ENGINE=InnoDB;' % key)
    return s[:m.start()] + b2 + s[m.end():]


s = open(P).read()
if '`evidence` JSON' in s:
    print('already edited')
    raise SystemExit(0)

head = '-- Redacted AI execution evidence, distributed traces and audit integrity.\n'
assert head in s
s = s.replace(head, head + '-- Edited 2026-12-28 for ai-audit (tools/codegen/gen-ai-audit-schema-edits.py): evidence from the AI events on\n'
                           '-- scm.audit.events.v1 grouped by run, per-tenant hash chain, anchors and integrity checks.\n', 1)

# execution_trace: one per run, with what the runtime's events say about it
s = col(s, 'execution_trace', 'agent_version_ref', 'BIGINT UNSIGNED NULL')
s = col(s, 'execution_trace', 'initiator_hash', 'BINARY(32) NULL')
s = add_after(s, 'execution_trace', 'run_uuid', ['`agent_id` VARCHAR(128) NULL', '`agent_code` VARCHAR(100) NULL',
                                                 '`task_title` VARCHAR(200) NULL', '`run_status` VARCHAR(32) NULL'])
s = add_after(s, 'execution_trace', 'started_at', [
    '`ended_at` DATETIME(6) NULL', '`last_event_at` DATETIME(6) NOT NULL',
    '`event_count` INT UNSIGNED NOT NULL DEFAULT 0', '`model_calls` INT UNSIGNED NOT NULL DEFAULT 0',
    '`tool_calls` INT UNSIGNED NOT NULL DEFAULT 0', '`denials` INT UNSIGNED NOT NULL DEFAULT 0',
    '`approvals` INT UNSIGNED NOT NULL DEFAULT 0', '`effects` INT UNSIGNED NOT NULL DEFAULT 0',
    '`input_tokens` BIGINT UNSIGNED NOT NULL DEFAULT 0', '`output_tokens` BIGINT UNSIGNED NOT NULL DEFAULT 0',
    '`cost_usd` DECIMAL(18,6) NOT NULL DEFAULT 0'])
s = add_key(s, 'execution_trace', 'KEY ix_trace_recent (tenant_id, `last_event_at`)')
s = add_key(s, 'execution_trace', 'KEY ix_trace_agent (tenant_id, `agent_id`, `last_event_at`)')

# trace_span: which service, and a short detail
s = add_after(s, 'trace_span', 'operation', ['`service` VARCHAR(64) NOT NULL', '`detail` VARCHAR(500) NULL'])

# audit_event: the envelope's facts as columns, and the redacted envelope itself
s = add_after(s, 'audit_event', 'redacted_ref', [
    '`category` VARCHAR(32) NOT NULL', '`action` VARCHAR(160) NOT NULL', '`outcome` VARCHAR(16) NOT NULL',
    '`severity` VARCHAR(16) NOT NULL', '`reason_code` VARCHAR(128) NULL', '`actor_type` VARCHAR(16) NOT NULL',
    '`actor_client_id` VARCHAR(255) NULL', '`resource_type` VARCHAR(64) NULL', '`resource_id` VARCHAR(128) NULL',
    '`correlation_id` VARCHAR(128) NULL', '`span_key` VARCHAR(100) NULL', '`evidence` JSON NOT NULL'])
s = add_key(s, 'audit_event', 'KEY ix_event_trace (tenant_id, `trace_id`, `occurred_at`)')
s = add_key(s, 'audit_event', 'KEY ix_event_time (tenant_id, `occurred_at`)')

# model_event
s = col(s, 'model_event', 'model_version_ref', 'BIGINT UNSIGNED NULL')
s = add_after(s, 'model_event', 'request_uuid', ['`provider` VARCHAR(32) NOT NULL', '`model_name` VARCHAR(128) NOT NULL'])
s = add_after(s, 'model_event', 'outcome', ['`stop_reason` VARCHAR(64) NULL', '`cost_usd` DECIMAL(18,6) NULL',
                                            '`prompt_hash` BINARY(32) NULL', '`response_hash` BINARY(32) NULL'])

# tool_event
s = col(s, 'tool_event', 'tool_version_ref', 'BIGINT UNSIGNED NULL')
s = col(s, 'tool_event', 'argument_hash', 'BINARY(32) NULL')
s = add_after(s, 'tool_event', 'invocation_uuid', ['`tool_name` VARCHAR(160) NOT NULL', '`effect` VARCHAR(32) NULL',
                                                   '`duration_ms` INT UNSIGNED NULL'])

# policy_event
s = col(s, 'policy_event', 'policy_version_ref', 'BIGINT UNSIGNED NULL')
s = add_after(s, 'policy_event', 'decision_uuid', ['`policy_code` VARCHAR(200) NOT NULL', '`subject` VARCHAR(160) NULL'])
s = add_after(s, 'policy_event', 'outcome', ['`reason_code` VARCHAR(128) NULL'])

# approval_event
s = col(s, 'approval_event', 'action_hash', 'BINARY(32) NULL')
s = add_after(s, 'approval_event', 'approval_uuid', ['`proposal_uuid` BINARY(16) NULL', '`command_type` VARCHAR(100) NULL',
                                                     '`summary` VARCHAR(500) NULL'])
s = add_key(s, 'approval_event', 'KEY ix_approval (tenant_id, `approval_uuid`)')

# business_effect
s = add_after(s, 'business_effect', 'command_uuid', ['`approval_uuid` BINARY(16) NULL', '`command_type` VARCHAR(100) NULL',
                                                     '`summary` VARCHAR(500) NULL'])

# audit_chain: its head
s = add_after(s, 'audit_chain', 'scope_code', ['`head_sequence` BIGINT UNSIGNED NOT NULL DEFAULT 0', '`head_hash` BINARY(32) NOT NULL'])

# integrity_check / integrity_issue
s = add_after(s, 'integrity_check', 'result', ['`kind` VARCHAR(16) NOT NULL', '`entries_checked` BIGINT UNSIGNED NOT NULL',
                                               '`head_sequence` BIGINT UNSIGNED NOT NULL', '`issue_count` INT UNSIGNED NOT NULL',
                                               '`duration_ms` INT UNSIGNED NOT NULL'])
s = add_after(s, 'integrity_issue', 'issue_code', ['`detail` VARCHAR(500) NOT NULL'])

open(P, 'w').write(s)
print('ok')
