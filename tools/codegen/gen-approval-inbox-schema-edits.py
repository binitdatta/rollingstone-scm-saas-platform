#!/usr/bin/env python3
"""Schema edits for approval-inbox (2026-12-22).

What the supplied scm_ai_hitl_db needs for the inbox the user chose (policies with stages and quorum, decisions bound to
the exact action, execution as the approving person after the domain's own rules):

  approval_policy     which action it governs (command_type), a name, and from which size on it applies (min_magnitude:
                      the request's size, e.g. a purchase order's total quantity; the matching policy with the highest
                      min_magnitude wins). quorum = the number of approvals the whole policy needs (sum of its stages).
  approval_stage      a name; required_role holds one or more roles, space separated (any of them may decide).
  approval_request    what is to be approved, copied from mcp-gateway's ProposalCreated event: the proposal, the action
                      type and target service, the agent and its tool call, summary, rationale, the payload (the exact
                      request the action hash covers), its size, the current stage; and what became of it (decided,
                      executed by whom, the domain service's answer). tool_version_ref becomes optional (the gateway's
                      event does not carry it).
  stage_instance      when the stage was completed.
  approval_candidate  the roles the person held when deciding (entitlement_ref becomes optional: no entitlement service).
  approval_exception  the domain service's answer when execution failed, and when.
  approval_history    who caused the transition, and a short detail.
  approval_metric     executed and failed counts.

Edits database/scm_ai_hitl_db.sql in place. Run once, on the schema as supplied: it asserts on the text it changes and
does nothing when it finds its own edits. Python standard library only.

    python3 tools/codegen/gen-approval-inbox-schema-edits.py
"""
import os, re

P = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/database/scm_ai_hitl_db.sql'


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
if '`proposal_uuid`' in s:
    print('already edited')
    raise SystemExit(0)

head = '-- Human approval of exact proposed agent actions.\n'
assert head in s
s = s.replace(head, head + '-- Edited 2026-12-22 for approval-inbox (tools/codegen/gen-approval-inbox-schema-edits.py): policies per action type and\n'
                           '-- size, request content from mcp-gateway proposals, decision roles, execution results.\n', 1)

# approval_policy: which action, from which size on
s = add_after(s, 'approval_policy', 'version', ['`command_type` VARCHAR(100) NOT NULL', '`name` VARCHAR(200) NOT NULL'])
s = add_after(s, 'approval_policy', 'risk_tier', ['`min_magnitude` DECIMAL(20,6) NOT NULL DEFAULT 0'])
s = add_key(s, 'approval_policy', 'KEY ix_policy_command (tenant_id, `command_type`, lifecycle_status, `min_magnitude`)')

# approval_stage: a name; one or more roles
s = add_after(s, 'approval_stage', 'sequence_no', ['`name` VARCHAR(100) NOT NULL'])
s = col(s, 'approval_stage', 'required_role', 'VARCHAR(255) NOT NULL')

# approval_request: the proposal it is about, and its outcome
s = col(s, 'approval_request', 'tool_version_ref', 'BIGINT UNSIGNED NULL')
s = add_after(s, 'approval_request', 'action_ref', [
    '`proposal_uuid` BINARY(16) NOT NULL',
    '`command_type` VARCHAR(100) NOT NULL',
    '`target_service` VARCHAR(100) NOT NULL',
    '`agent_client_id` VARCHAR(255) NOT NULL',
    '`invocation_uuid` BINARY(16) NULL',
    '`summary` VARCHAR(500) NOT NULL',
    '`rationale` VARCHAR(2000) NULL',
    '`payload` JSON NOT NULL',
    '`magnitude` DECIMAL(20,6) NOT NULL DEFAULT 0',
    '`current_stage` INT UNSIGNED NULL'])
s = add_after(s, 'approval_request', 'expires_at', [
    '`decided_at` DATETIME(6) NULL',
    '`executed_at` DATETIME(6) NULL',
    '`executed_by` VARCHAR(255) NULL',
    '`result_ref` VARCHAR(255) NULL',
    '`result` JSON NULL'])
s = add_key(s, 'approval_request', 'UNIQUE KEY uq_request_proposal (tenant_id, `proposal_uuid`)')
s = add_key(s, 'approval_request', 'KEY ix_request_command (tenant_id, `command_type`, `status`)')

# stage_instance: when it was completed
s = add_after(s, 'stage_instance', 'status', ['`completed_at` DATETIME(6) NULL'])

# approval_candidate: the roles held when deciding
s = col(s, 'approval_candidate', 'entitlement_ref', 'BIGINT UNSIGNED NULL')
s = add_after(s, 'approval_candidate', 'approver_subject', ['`approver_name` VARCHAR(255) NULL', '`roles_held` VARCHAR(500) NOT NULL'])

# approval_exception: the domain service's answer
s = add_after(s, 'approval_exception', 'status', ['`http_status` SMALLINT UNSIGNED NULL', '`detail` VARCHAR(1000) NULL',
                                                  '`occurred_at` DATETIME(6) NOT NULL'])

# approval_history: who and what
s = add_after(s, 'approval_history', 'occurred_at', ['`actor` VARCHAR(255) NULL', '`detail` VARCHAR(500) NULL'])

# approval_metric: executed and failed
s = add_after(s, 'approval_metric', 'rejected_count', ['`executed_count` BIGINT UNSIGNED NOT NULL DEFAULT 0',
                                                       '`failed_count` BIGINT UNSIGNED NOT NULL DEFAULT 0'])

open(P, 'w').write(s)
print('edited', P)
