#!/usr/bin/env python3
"""Schema edits for warehouse-outbound-service (2026-12-21): codes as references, outbound orders built from
order-management's released fulfillment orders (hand-off command id, order line numbers, inventory allocation keys,
order unit + base unit), picked / short quantities, pick lines that stand on one reserved inventory balance, and the
command log to inventory-service (ISSUE at pick confirm, RELEASE for short picks and cancellations).

Edits database/scm_warehouse_outbound_order_db.sql and database/scm_picking_db.sql. Run once, on the schemas as
supplied: it asserts on the text it changes and does nothing when it finds its own edits. Python standard library only.

    python3 tools/codegen/gen-warehouse-outbound-schema-edits.py
"""
import os, re

D = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/database/'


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


def add(s, t, after, lines):
    """Add columns after a column."""
    m = block(s, t); b = m.group(0)
    i = b.index('\n  `%s` ' % after); j = b.index('\n', i + 1)
    b2 = b[:j] + ''.join('\n  ' + l + ',' for l in lines) + b[j:]
    return s[:m.start()] + b2 + s[m.end():]


def con(s, t, lines):
    """Add keys / constraints at the end of a table."""
    m = block(s, t); b = m.group(0)
    i = b.rindex('\n) ENGINE=InnoDB;')
    b2 = b[:i] + ''.join(',\n  ' + l for l in lines) + b[i:]
    return s[:m.start()] + b2 + s[m.end():]


def sub(s, t, old, new):
    """Replace text inside one table (exactly once)."""
    m = block(s, t); b = m.group(0)
    assert b.count(old) == 1, (t, old)
    return s[:m.start()] + b.replace(old, new) + s[m.end():]


def after_table(s, t, text):
    """Insert text (e.g. an ALTER TABLE) right after a table's CREATE statement."""
    m = block(s, t)
    return s[:m.end()] + '\n' + text + s[m.end():]


V = 'VARCHAR(64) NOT NULL'; VN = 'VARCHAR(64) NULL'
C = '`comment` VARCHAR(1000) NULL'
Q0 = 'DECIMAL(20,6) NOT NULL DEFAULT 0'
RETRY = ['`attempts` INT UNSIGNED NOT NULL DEFAULT 0', '`last_error` VARCHAR(1000) NULL', '`next_attempt_at` DATETIME(6) NULL']

# ---------------------------------------------------------------------------------------------- outbound orders
F = D + 'scm_warehouse_outbound_order_db.sql'
s = open(F).read()
if 'source_command_id' in s:
    print('outbound order: already edited')
else:
    # One outbound order per released fulfillment order (order-management). Facility, owner (legal entity = inventory
    # owner) and customer by code; fulfillment_ref = the fulfillment number; source_command_id = the hand-off's command
    # id (FulfillmentReleased.commandId): a redelivered event is recognised by it.
    s = col(s, 'outbound_order', 'facility_ref', V)
    s = col(s, 'outbound_order', 'owner_ref', V)
    s = col(s, 'outbound_order', 'fulfillment_ref', V)
    s = col(s, 'outbound_order', 'destination_ref', VN)
    s = add(s, 'outbound_order', 'outbound_number', ['`source_order_ref` VARCHAR(64) NOT NULL', '`source_command_id` BINARY(16) NOT NULL',
                                                     '`service_level` VARCHAR(64) NULL'])
    s = add(s, 'outbound_order', 'partial_allowed', [C])
    s = con(s, 'outbound_order', ['UNIQUE KEY (tenant_id, `source_command_id`)'])

    # Lines: the order line number, the allocation inventory holds for it, the order's unit and its conversion.
    # Quantities in the item's base unit (base_uom), the unit inventory counts: requested = picked + short + cancelled
    # + still open; shipped never exceeds picked.
    s = col(s, 'outbound_line', 'item_ref', V)
    s = add(s, 'outbound_line', 'line_number', ['`order_line_number` INT UNSIGNED NOT NULL', '`allocation_key` VARCHAR(64) NOT NULL',
                                                '`uom_code` VARCHAR(64) NOT NULL', '`base_units_per_uom` DECIMAL(20,6) NOT NULL DEFAULT 1'])
    s = add(s, 'outbound_line', 'shipped_qty', ['`picked_qty` ' + Q0, '`short_qty` ' + Q0])
    s = sub(s, 'outbound_line', 'CHECK (requested_qty > 0 AND cancelled_qty >= 0 AND shipped_qty >= 0 AND cancelled_qty + shipped_qty <= requested_qty)',
            'CHECK (requested_qty > 0 AND cancelled_qty >= 0 AND shipped_qty >= 0 AND picked_qty >= 0 AND short_qty >= 0 '
            'AND cancelled_qty + short_qty + picked_qty <= requested_qty AND shipped_qty <= picked_qty AND base_units_per_uom > 0)')

    s = add(s, 'outbound_hold', 'reason_code', [C])
    s = add(s, 'outbound_status_history', 'reason_code', [C])
    s = add(s, 'outbound_cancellation', 'reason_code', [C])
    s = add(s, 'outbound_shortage', 'resolution_code', ['`short_pick_ref` BIGINT UNSIGNED NULL'])

    # What inventory holds for a line (its allocation, by id and key), mirrored from inventory's answers. Two outbound
    # lines may stand on one allocation, so the allocation is unique per line, not per tenant.
    s = add(s, 'allocation_projection', 'allocation_ref', ['`allocation_key` VARCHAR(64) NOT NULL'])
    s = sub(s, 'allocation_projection', 'UNIQUE KEY (tenant_id, `allocation_ref`)', 'UNIQUE KEY (tenant_id, `line_id`, `allocation_ref`)')

    # The stand-in shipment (until shipping-service exists): shipment number, carrier code and tracking number.
    s = col(s, 'shipment_projection', 'shipment_ref', V)
    s = col(s, 'shipment_projection', 'carrier_ref', VN)
    s = add(s, 'shipment_projection', 'carrier_ref', ['`tracking_number` VARCHAR(100) NULL'])

    s = s.replace('-- MySQL 8.0.16+',
                  '-- References to other services hold their codes (facility, owner = legal entity, customer, item, carrier);\n'
                  '-- fulfillment_ref is order-management\'s fulfillment number (warehouse-outbound-service, 2026-12-21).\n'
                  '-- outbound_instruction, outbound_line_instruction, outbound_service_requirement, wave_assignment_projection,\n'
                  '-- work_projection, packing_projection, outbound_exception and outbound_reconciliation* are kept for later.\n'
                  '-- MySQL 8.0.16+', 1)
    open(F, 'w').write(s)
    print('outbound order: ok')

# ---------------------------------------------------------------------------------------------- picking
F = D + 'scm_picking_db.sql'
s = open(F).read()
if 'cancellation_ref' in s:
    print('picking: already edited')
else:
    # Pick strategy = governed setup (four-eyes), one code per tenant; facility NULL = every facility. It says how pick
    # work is cut (DISCRETE: one outbound order per run, one work per source location), which container type the
    # picker fills and where picked containers are handed off. rules is kept for later.
    s = col(s, 'pick_strategy', 'facility_ref', VN)
    s = col(s, 'pick_strategy', 'rules', 'JSON NULL')
    s = col(s, 'pick_strategy', 'version', 'INT UNSIGNED NOT NULL DEFAULT 1')
    s = add(s, 'pick_strategy', 'code', ['`name` VARCHAR(200) NOT NULL'])
    s = add(s, 'pick_strategy', 'method', ['`container_type` VARCHAR(64) NOT NULL', '`staging_location_ref` VARCHAR(64) NULL'])
    s = sub(s, 'pick_strategy', 'UNIQUE KEY (tenant_id, `facility_ref`, `code`, `version`)', 'UNIQUE KEY (tenant_id, `code`)')

    s = col(s, 'pick_run', 'facility_ref', V)
    s = add(s, 'pick_run', 'strategy_id', ['`outbound_order_ref` BIGINT UNSIGNED NOT NULL', '`release_request_ref` BIGINT UNSIGNED NULL'])
    s = con(s, 'pick_run', ['KEY (tenant_id, `outbound_order_ref`)'])
    s = col(s, 'pick_batch', 'zone_ref', VN)

    # Pick work: one source location of a run, walked in sequence_no order. No generic task service yet: task_ref NULL.
    s = col(s, 'pick_work', 'task_ref', 'BIGINT UNSIGNED NULL')
    s = col(s, 'pick_work', 'source_location_ref', V)
    s = add(s, 'pick_work', 'work_number', ['`facility_ref` VARCHAR(64) NOT NULL', '`sequence_no` INT UNSIGNED NOT NULL DEFAULT 0'])
    s = add(s, 'pick_work', 'priority', ['`assigned_at` DATETIME(6) NULL', '`completed_at` DATETIME(6) NULL'])
    s = con(s, 'pick_work', ['UNIQUE KEY (tenant_id, `work_number`)', 'KEY (tenant_id, `facility_ref`, `status`, `priority`)'])

    # Pick line: one reserved inventory balance (balance_ref, from GET /allocations/{key}) for one outbound line.
    # Quantities in the base unit.
    s = sub(s, 'pick_line', '`allocation_detail_ref` BIGINT UNSIGNED NOT NULL', '`balance_ref` BIGINT UNSIGNED NOT NULL')
    s = sub(s, 'pick_line', 'UNIQUE KEY (tenant_id, `work_id`, `allocation_detail_ref`, `outbound_line_ref`)',
            'UNIQUE KEY (tenant_id, `work_id`, `balance_ref`, `outbound_line_ref`)')
    s = col(s, 'pick_line', 'item_ref', V)
    s = col(s, 'pick_line', 'owner_ref', V)
    s = add(s, 'pick_line', 'outbound_line_ref', ['`outbound_order_ref` BIGINT UNSIGNED NOT NULL', '`order_line_number` INT UNSIGNED NOT NULL',
                                                  '`allocation_key` VARCHAR(64) NOT NULL'])
    s = add(s, 'pick_line', 'owner_ref', ['`location_ref` VARCHAR(64) NOT NULL', '`lot_code` VARCHAR(64) NULL', '`lpn` VARCHAR(64) NULL'])

    # Containers are totes / cartons the picker scans; no handling-unit service yet: container_ref NULL.
    s = col(s, 'pick_container', 'container_ref', 'BIGINT UNSIGNED NULL')

    # No RF sessions yet (later): a confirmation needs no session. Lot and source LPN as codes.
    s = col(s, 'pick_confirmation', 'session_id', 'BIGINT UNSIGNED NULL')
    s = col(s, 'pick_confirmation', 'source_hu_ref', VN)
    s = col(s, 'pick_confirmation', 'lot_ref', VN)

    # The command log to inventory-service, written in the same transaction as the pick: ISSUE (a confirmation: take
    # the picked quantity of that balance off hand), RELEASE (a short pick or a cancelled line: give the reservation
    # back). command_uuid is inventory's Idempotency-Key. PENDING -> CONFIRMED, or FAILED (refused / too many attempts).
    s = col(s, 'pick_inventory_command', 'confirmation_id', 'BIGINT UNSIGNED NULL')
    s = add(s, 'pick_inventory_command', 'confirmation_id', ['`short_pick_id` BIGINT UNSIGNED NULL', '`cancellation_ref` BIGINT UNSIGNED NULL',
                                                             '`outbound_order_ref` BIGINT UNSIGNED NOT NULL', '`outbound_line_ref` BIGINT UNSIGNED NOT NULL',
                                                             '`allocation_key` VARCHAR(64) NOT NULL', '`balance_ref` BIGINT UNSIGNED NULL',
                                                             '`quantity` DECIMAL(20,6) NOT NULL', '`on_behalf_of` VARCHAR(255) NULL'])
    s = add(s, 'pick_inventory_command', 'completed_at', ['`target_reference` VARCHAR(64) NULL'] + RETRY)
    s = con(s, 'pick_inventory_command', ['KEY (tenant_id, `status`, `next_attempt_at`)', 'KEY (tenant_id, `outbound_order_ref`)',
                                          'CHECK (quantity > 0 AND attempts >= 0)',
                                          'CHECK (confirmation_id IS NOT NULL OR short_pick_id IS NOT NULL OR cancellation_ref IS NOT NULL)'])

    s = add(s, 'short_pick', 'status', [C])
    s = after_table(s, 'short_pick', '-- pick_inventory_command is created before short_pick: its reference to it is added here.\n'
                    'ALTER TABLE `pick_inventory_command` ADD FOREIGN KEY (tenant_id, `short_pick_id`) REFERENCES `short_pick` (tenant_id, id);\n')
    s = col(s, 'pick_handoff', 'destination_location_ref', V)
    s = add(s, 'pick_status_history', 'actor_subject', ['`reason_code` VARCHAR(64) NULL'])

    s = s.replace('-- MySQL 8.0.16+',
                  '-- References to other services hold their codes (facility, item, owner, locations, lot, LPN); balance_ref is\n'
                  '-- inventory-service\'s stock balance id, outbound_*_ref the ids in scm_warehouse_outbound_order_db (same service,\n'
                  '-- warehouse-outbound-service, 2026-12-21). pick_destination, pick_session, pick_scan, pick_serial, pick_weight,\n'
                  '-- pick_reallocation, pick_verification, pick_reversal and pick_metric are kept for later.\n'
                  '-- MySQL 8.0.16+', 1)
    open(F, 'w').write(s)
    print('picking: ok')
