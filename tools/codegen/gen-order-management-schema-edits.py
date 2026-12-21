#!/usr/bin/env python3
"""Schema edits for order-management-service (2026-12-21): codes as references, a ship-from facility per delivery group,
reservations that stand on inventory-service's allocations (not on the local availability projection, which is for
later), and the command log to inventory (ALLOCATE / RELEASE / ISSUE).

Run once, on the schema as supplied: it asserts on the text it changes and does nothing when it finds its own edits.
Python standard library only.

    python3 tools/codegen/gen-order-management-schema-edits.py
"""
import os, re

D = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/database/'
F = D + 'scm_order_management_db.sql'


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


V = 'VARCHAR(64) NOT NULL'; VN = 'VARCHAR(64) NULL'
s = open(F).read()
if 'inventory_command' in s:
    print('already edited')
    raise SystemExit(0)

# Setup: a sales channel may name the facility its orders ship from by default.
s = add(s, 'sales_channel', 'channel_type', ['`default_facility_ref` VARCHAR(64) NULL'])

# Orders: customer (customer-master), legal entity (enterprise; also the inventory owner), item (item-service) by code.
s = col(s, 'order_header', 'customer_ref', VN)
s = col(s, 'order_header', 'organization_ref', V)
s = add(s, 'order_header', 'grand_total', ['`revision` INT UNSIGNED NOT NULL DEFAULT 0', '`comment` VARCHAR(1000) NULL'])
s = col(s, 'order_line', 'item_ref', V)
s = add(s, 'order_line', 'uom_code', ['`base_uom_code` VARCHAR(64) NULL',
                                      '`base_units_per_uom` DECIMAL(20,6) NOT NULL DEFAULT 1'])

# Delivery groups: where the goods ship from (no sourcing yet: the order taker picks it, the channel gives a default).
s = col(s, 'order_delivery_group', 'destination_facility_ref', VN)
s = add(s, 'order_delivery_group', 'group_number', ['`ship_from_facility_ref` VARCHAR(64) NOT NULL'])

# Reservations mirror inventory allocations: one per line and delivery group, quantities in the item's base unit.
s = col(s, 'network_reservation', 'position_id', 'BIGINT UNSIGNED NULL')
s = sub(s, 'network_reservation', '\n  FOREIGN KEY (tenant_id, `position_id`) REFERENCES `availability_position` (tenant_id, id),', '')
s = add(s, 'network_reservation', 'order_line_id', ['`group_id` BIGINT UNSIGNED NOT NULL', '`facility_ref` VARCHAR(64) NOT NULL',
                                                    '`owner_ref` VARCHAR(64) NOT NULL', '`item_ref` VARCHAR(64) NOT NULL',
                                                    '`base_uom_code` VARCHAR(64) NULL', '`requested_qty` DECIMAL(20,6) NOT NULL',
                                                    '`issued_qty` DECIMAL(20,6) NOT NULL DEFAULT 0',
                                                    '`inventory_allocation_ref` BIGINT UNSIGNED NULL'])
s = sub(s, 'network_reservation', 'CHECK (reserved_qty > 0 AND released_qty >= 0 AND transferred_qty >= 0 AND released_qty + transferred_qty <= reserved_qty)',
        'CHECK (requested_qty > 0 AND reserved_qty >= 0 AND reserved_qty <= requested_qty AND released_qty >= 0 AND transferred_qty >= 0 '
        'AND issued_qty >= 0 AND released_qty + transferred_qty + issued_qty <= reserved_qty)')
s = con(s, 'network_reservation', ['FOREIGN KEY (tenant_id, `group_id`) REFERENCES `order_delivery_group` (tenant_id, id)'])

s = col(s, 'fulfillment_order', 'facility_ref', V)
s = add(s, 'fulfillment_order', 'fulfillment_method', ['`group_id` BIGINT UNSIGNED NOT NULL'])
s = con(s, 'fulfillment_order', ['FOREIGN KEY (tenant_id, `group_id`) REFERENCES `order_delivery_group` (tenant_id, id)'])
s = add(s, 'fulfillment_line', 'quantity', ['`shipped_qty` DECIMAL(20,6) NOT NULL DEFAULT 0'])
s = sub(s, 'fulfillment_line', 'CHECK (quantity > 0)', 'CHECK (quantity > 0 AND shipped_qty >= 0 AND shipped_qty <= quantity)')

s = add(s, 'backorder', 'order_line_id', ['`group_id` BIGINT UNSIGNED NOT NULL'])
s = con(s, 'backorder', ['FOREIGN KEY (tenant_id, `group_id`) REFERENCES `order_delivery_group` (tenant_id, id)'])
s = add(s, 'order_cancellation', 'reason_code', ['`comment` VARCHAR(1000) NULL'])
s = add(s, 'order_hold', 'reason_code', ['`comment` VARCHAR(1000) NULL'])
s = add(s, 'order_status_history', 'reason_code', ['`comment` VARCHAR(1000) NULL'])

# The command log: what is still to be sent to inventory-service. Written in the order's transaction, sent afterwards
# by a dispatcher with retries; command_id is the Idempotency-Key at inventory (a resend is counted once).
CMD = '''-- Command log to inventory-service (order-management-service, 2026-12-21): ALLOCATE (reserve for a line and delivery group),
-- RELEASE (give back), ISSUE (shipped). Saved with the order change, sent afterwards with retries. Quantities in the item's
-- base unit; NULL quantity = everything still reserved. PENDING -> CONFIRMED, or FAILED (refused / too many attempts).
CREATE TABLE `inventory_command` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `order_id` BIGINT UNSIGNED NOT NULL,
  `reservation_id` BIGINT UNSIGNED NOT NULL,
  `fulfillment_line_id` BIGINT UNSIGNED NULL,
  `command_id` BINARY(16) NOT NULL,
  `command_type` VARCHAR(64) NOT NULL,
  `quantity` DECIMAL(20,6) NULL,
  `status` VARCHAR(64) NOT NULL,
  `on_behalf_of` VARCHAR(255) NULL,
  `result_qty` DECIMAL(20,6) NULL,
  `target_reference` VARCHAR(64) NULL,
  `submitted_at` DATETIME(6) NOT NULL,
  `confirmed_at` DATETIME(6) NULL,
  `attempts` INT UNSIGNED NOT NULL DEFAULT 0,
  `last_error` VARCHAR(1000) NULL,
  `next_attempt_at` DATETIME(6) NULL,
  lifecycle_status ENUM('ACTIVE','INACTIVE','DRAFT','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
  row_version BIGINT UNSIGNED NOT NULL DEFAULT 0,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  created_by VARCHAR(255) NOT NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  updated_by VARCHAR(255) NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE KEY (id),
  KEY ix_tenant_lifecycle (tenant_id, lifecycle_status, id),
  FOREIGN KEY (tenant_id) REFERENCES tenant_registry(tenant_id),
  FOREIGN KEY (tenant_id, `order_id`) REFERENCES `order_header` (tenant_id, id),
  FOREIGN KEY (tenant_id, `reservation_id`) REFERENCES `network_reservation` (tenant_id, id),
  FOREIGN KEY (tenant_id, `fulfillment_line_id`) REFERENCES `fulfillment_line` (tenant_id, id),
  UNIQUE KEY (tenant_id, `command_id`),
  KEY (tenant_id, `status`, `next_attempt_at`),
  CHECK (quantity IS NULL OR quantity > 0),
  CHECK (attempts >= 0)
) ENGINE=InnoDB;

'''
i = s.index('CREATE TABLE `order_cancellation` (')
i = s.rindex('\n\n', 0, i) + 2
s = s[:i] + CMD + s[i:]

s = s.replace('-- MySQL 8.0.16+',
              '-- References to other services hold their codes (customer, legal entity = inventory owner, item, facilities);\n'
              '-- reservations stand on inventory-service allocations through inventory_command (order-management-service,\n'
              '-- 2026-12-21). availability_*, sourcing_*, order_promise, payment_reference, customer_pickup, order_exception and\n'
              '-- order_shipment_projection are kept for later.\n-- MySQL 8.0.16+', 1)
open(F, 'w').write(s)
print('ok')
