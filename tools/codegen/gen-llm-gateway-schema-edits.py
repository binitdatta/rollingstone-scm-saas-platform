#!/usr/bin/env python3
"""Schema edits for llm-gateway (2026-12-22).

What the supplied scm_llm_gateway_db and scm_ai_cost_db need for the gateway the user chose (a Messages API proxy in front
of Claude, Opus 5.5 by default with a per-agent model chosen by AI governance, hard-stop budgets per agent and per tenant,
per day and per month, reserved before the call and settled on real usage):

scm_llm_gateway_db
  routing_policy    the agent it applies to (NULL = the tenant default) and why it was changed.
  model_request     the calling agent (its Keycloak client id; agent_version_ref becomes optional: no agent registry yet),
                    the model asked for, routed to and served by (server-side fallback), streaming, max_tokens, the cost
                    reserved and the cost settled, how it ended (stop reason, error code, HTTP status), latency, provider,
                    correlation id. Prompts and replies are never stored: input_hash / response_hash only.
  routing_decision  the model chosen, the policy version, a longer reason.
  model_attempt     latency and time to first byte.
  model_usage       one row per attempt of the API's usage.iterations (a refused attempt and its fallback are billed
                    separately): cache writes (5 minute and 1 hour), the model that ran it, its cost. input_tokens holds
                    the whole prompt (uncached + cache reads + cache writes), so cached_input_tokens <= input_tokens holds.
  model_error       HTTP status, error type, message (never the prompt).
  gateway_metric    cost, cache reads, refusals (budget or policy) per deployment and hour.

scm_ai_cost_db
  budget_policy     a period type (DAY or MONTH): one scope has a daily and a monthly budget; the reason of a change.
  budget_reservation the model request it belongs to (one call reserves in up to four periods: agent day and month,
                    tenant day and month) and the amount settled.
  reservation_event what happened (RESERVE, SETTLE, RELEASE, EXPIRE).
  usage_event       the model request, the agent, the model, the kind of attempt.
  budget_alert      one alert per period and threshold.
  budget_override   the reason for the extra amount.
  cost_metric       request count and cache reads per scope and hour.
  cost_allocation   the supplied CHECK (`amount`>=0 U:`charge_id`,`scope_id`) is not valid SQL: it becomes CHECK
                    (`amount`>=0) and UNIQUE KEY (tenant_id, charge_id, scope_id), which is what the "U:" note meant.

Edits both files in place. Run once, on the schema as supplied: it asserts on the text it changes and does nothing when
it finds its own edits. Python standard library only.

    python3 tools/codegen/gen-llm-gateway-schema-edits.py
"""
import os, re

D = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/database/'
MARK = '-- llm-gateway schema edits (2026-12-22) applied.'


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


def mark(s):
    lines = s.split('\n')
    lines.insert(3, MARK)
    return '\n'.join(lines)


ASCII = 'CHARACTER SET ascii COLLATE ascii_bin'

# ---------------------------------------------------------------- scm_llm_gateway_db
p = D + 'scm_llm_gateway_db.sql'
s = open(p).read()
if MARK in s:
    print('scm_llm_gateway_db: already edited')
else:
    s = add_after(s, 'routing_policy', 'selection_rule', ['`agent_client_id` VARCHAR(255) NULL', '`change_reason` VARCHAR(500) NULL'])
    s = add_key(s, 'routing_policy', 'KEY ix_agent_policy (tenant_id, `agent_client_id`, lifecycle_status)')

    s = col(s, 'model_request', 'agent_version_ref', 'BIGINT UNSIGNED NULL')
    s = add_after(s, 'model_request', 'agent_version_ref', ['`agent_client_id` VARCHAR(255) NOT NULL'])
    s = add_after(s, 'model_request', 'requested_at', [
        '`requested_model` VARCHAR(100) NOT NULL', '`routed_model` VARCHAR(100) NULL', '`served_model` VARCHAR(100) NULL',
        '`provider_code` VARCHAR(100) NULL', '`stream_mode` BOOLEAN NOT NULL', '`max_tokens` INT UNSIGNED NOT NULL',
        '`currency_code` CHAR(3) %s NOT NULL DEFAULT \'USD\'' % ASCII, '`estimated_cost` DECIMAL(20,6) NULL',
        '`actual_cost` DECIMAL(20,6) NULL', '`stop_reason` VARCHAR(64) NULL', '`error_code` VARCHAR(100) NULL',
        '`http_status` SMALLINT UNSIGNED NULL', '`completed_at` DATETIME(6) NULL', '`latency_ms` INT UNSIGNED NULL',
        '`correlation_id` VARCHAR(64) NOT NULL'])
    s = add_key(s, 'model_request', 'KEY ix_agent_requests (tenant_id, `agent_client_id`, `requested_at`)')

    s = col(s, 'routing_decision', 'reason', 'VARCHAR(500) NOT NULL')
    s = add_after(s, 'routing_decision', 'decision_no', ['`selected_model` VARCHAR(100) NOT NULL', '`policy_version` INT UNSIGNED NOT NULL'])

    s = add_after(s, 'model_attempt', 'ended_at', ['`latency_ms` INT UNSIGNED NULL', '`first_byte_ms` INT UNSIGNED NULL'])

    s = add_after(s, 'model_usage', 'cached_input_tokens', ['`cache_creation_tokens` BIGINT UNSIGNED NOT NULL DEFAULT 0',
                                                           '`cache_creation_1h_tokens` BIGINT UNSIGNED NOT NULL DEFAULT 0'])
    s = add_after(s, 'model_usage', 'estimated', ['`iteration_no` SMALLINT UNSIGNED NOT NULL DEFAULT 1',
                                                  '`iteration_type` VARCHAR(32) NOT NULL DEFAULT \'message\'',
                                                  '`model_code` VARCHAR(100) NOT NULL', '`cost_amount` DECIMAL(20,6) NOT NULL DEFAULT 0'])
    s = replace_in(s, 'model_usage', 'CHECK (`cached_input_tokens`<=`input_tokens` AND',
                   'CHECK (`cached_input_tokens`+`cache_creation_tokens`<=`input_tokens` AND `cache_creation_1h_tokens`<=`cache_creation_tokens` AND')

    s = add_after(s, 'model_error', 'detail_ref', ['`http_status` SMALLINT UNSIGNED NULL', '`error_type` VARCHAR(64) NULL',
                                                   '`message` VARCHAR(1000) NULL'])

    s = add_after(s, 'gateway_metric', 'output_tokens', ['`cache_read_tokens` BIGINT UNSIGNED NOT NULL DEFAULT 0',
                                                         '`refused_count` BIGINT UNSIGNED NOT NULL DEFAULT 0',
                                                         '`cost_amount` DECIMAL(20,6) NOT NULL DEFAULT 0'])
    open(p, 'w').write(mark(s))
    print('scm_llm_gateway_db: edited')

# ---------------------------------------------------------------- scm_ai_cost_db
p = D + 'scm_ai_cost_db.sql'
s = open(p).read()
if MARK in s:
    print('scm_ai_cost_db: already edited')
else:
    s = replace_in(s, 'cost_allocation', 'CHECK (`amount`>=0 U:`charge_id`,`scope_id`)',
                   'CHECK (`amount`>=0),\n  UNIQUE KEY (tenant_id, `charge_id`, `scope_id`)')

    s = add_after(s, 'budget_policy', 'scope_id', ["`period_type` ENUM('DAY','MONTH') NOT NULL"])
    s = add_after(s, 'budget_policy', 'hard_limit', ['`change_reason` VARCHAR(500) NULL'])
    s = replace_in(s, 'budget_policy', 'UNIQUE KEY (tenant_id, `scope_id`, `version`)',
                   'UNIQUE KEY (tenant_id, `scope_id`, `period_type`, `version`)')

    s = add_after(s, 'budget_reservation', 'agent_run_uuid', ['`request_uuid` BINARY(16) NOT NULL'])
    s = add_after(s, 'budget_reservation', 'status', ['`settled_amount` DECIMAL(20,6) NULL'])
    s = add_key(s, 'budget_reservation', 'KEY ix_request (tenant_id, `request_uuid`)')
    s = add_key(s, 'budget_reservation', 'KEY ix_open (`status`, `expires_at`)')

    s = add_after(s, 'reservation_event', 'event_uuid', ['`event_type` VARCHAR(32) NOT NULL'])

    s = add_after(s, 'usage_event', 'agent_run_uuid', ['`request_uuid` BINARY(16) NOT NULL', '`agent_client_id` VARCHAR(255) NOT NULL',
                                                       '`model_code` VARCHAR(100) NOT NULL',
                                                       '`iteration_type` VARCHAR(32) NOT NULL DEFAULT \'message\''])
    s = add_key(s, 'usage_event', 'KEY ix_request (tenant_id, `request_uuid`)')

    s = add_key(s, 'budget_alert', 'UNIQUE KEY uq_period_threshold (tenant_id, `period_id`, `threshold_id`)')
    s = add_after(s, 'budget_override', 'expires_at', ['`reason` VARCHAR(500) NOT NULL'])
    s = add_after(s, 'cost_metric', 'output_tokens', ['`cache_read_tokens` BIGINT UNSIGNED NOT NULL DEFAULT 0',
                                                      '`request_count` BIGINT UNSIGNED NOT NULL DEFAULT 0'])
    open(p, 'w').write(mark(s))
    print('scm_ai_cost_db: edited')
