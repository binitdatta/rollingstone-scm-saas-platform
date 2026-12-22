#!/usr/bin/env python3
"""Schema edits for mcp-gateway (2026-12-22): grants name the agent's Keycloak client (the agent registry of
agent-runtime does not exist yet, so agent_version_ref becomes optional), every tool call keeps who called it, with
what (redacted, size-capped arguments) and how long it took, and a proposal (business_command) keeps what it proposes,
why, and who decided it.

Edits database/scm_mcp_registry_db.sql. Run once, on the schema as supplied: it asserts on the text it changes and
does nothing when it finds its own edits. Python standard library only.

    python3 tools/codegen/gen-mcp-gateway-schema-edits.py
"""
import os, re

P = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/database/scm_mcp_registry_db.sql'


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
if '`agent_client_id`' in s:
    print('already edited')
    raise SystemExit(0)

s = s.replace('-- MCP server, tool contract, authorization and invocation metadata.\n',
              '-- MCP server, tool contract, authorization and invocation metadata.\n'
              '-- Edited 2026-12-22 for mcp-gateway (tools/codegen/gen-mcp-gateway-schema-edits.py): agent client ids on grants,\n'
              '-- calls and proposals; call arguments/duration; proposal content and decision.\n', 1)

# tool_grant: the agent is its Keycloak client until agent-runtime's registry exists
s = col(s, 'tool_grant', 'agent_version_ref', 'BIGINT UNSIGNED NULL')
s = add_after(s, 'tool_grant', 'version_id', ['`agent_client_id` VARCHAR(255) NOT NULL'])
s = add_key(s, 'tool_grant', 'KEY ix_grant_agent (tenant_id, `agent_client_id`, lifecycle_status)')

# tool_request: who, with what, how long
s = add_after(s, 'tool_request', 'agent_run_uuid', ['`agent_client_id` VARCHAR(255) NOT NULL', '`agent_subject` VARCHAR(255) NULL'])
s = add_after(s, 'tool_request', 'argument_ref', ['`arguments` JSON NULL', '`correlation_id` VARCHAR(64) NOT NULL'])
s = add_after(s, 'tool_request', 'requested_at', ['`finished_at` DATETIME(6) NULL', '`duration_ms` INT UNSIGNED NULL'])
s = add_key(s, 'tool_request', 'KEY ix_request_agent (tenant_id, `agent_client_id`, `requested_at`)')

# tool_result: size and downstream status
s = add_after(s, 'tool_result', 'result_ref', ['`result_bytes` INT UNSIGNED NOT NULL DEFAULT 0', '`http_status` SMALLINT UNSIGNED NULL'])

# tool_exception: a readable detail
s = add_after(s, 'tool_exception', 'evidence_ref', ['`detail` VARCHAR(1000) NULL'])

# business_command: the proposal itself and its decision
s = add_after(s, 'business_command', 'target_service', [
    '`command_type` VARCHAR(100) NOT NULL', '`agent_client_id` VARCHAR(255) NOT NULL', '`summary` VARCHAR(500) NOT NULL',
    '`rationale` VARCHAR(2000) NULL', '`payload` JSON NOT NULL'])
s = add_after(s, 'business_command', 'status', [
    '`decided_at` DATETIME(6) NULL', '`decided_by` VARCHAR(255) NULL', '`decision_note` VARCHAR(500) NULL'])
s = add_key(s, 'business_command', 'KEY ix_command_status (tenant_id, `status`, created_at)')

open(P, 'w').write(s)
print('edited', P)
