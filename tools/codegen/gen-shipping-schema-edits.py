#!/usr/bin/env python3
"""Schema edits for shipping-service (2026-12-21): codes as references (facility, owner, customer, item, carrier,
carrier service), shipments built from warehouse-outbound's staged orders (one shipment per outbound order, one
package per handed-off tote, weighed later), carrier bookings and labels made by the built-in carrier simulator, one
OPEN manifest per facility and carrier, one ship confirmation per shipment.

Edits database/scm_shipping_db.sql. Run once, on the schema as supplied: it asserts on the text it changes and does
nothing when it finds its own edits. Python standard library only.

    python3 tools/codegen/gen-shipping-schema-edits.py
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


V = 'VARCHAR(64) NOT NULL'; VN = 'VARCHAR(64) NULL'
C = '`comment` VARCHAR(1000) NULL'

F = D + 'scm_shipping_db.sql'
s = open(F).read()
if 'open_manifest_key' in s:
    print('shipping: already edited')
else:
    # One shipment per outbound order (warehouse-outbound-service, OutboundStaged). Facility, owner (legal entity),
    # customer (destination_ref), carrier and carrier service by code; mode PARCEL in the POC.
    s = col(s, 'shipment', 'facility_ref', V)
    s = col(s, 'shipment', 'carrier_ref', VN)
    s = col(s, 'shipment', 'carrier_service_ref', VN)
    s = col(s, 'shipment', 'destination_ref', VN)
    s = add(s, 'shipment', 'shipment_number', ['`owner_ref` VARCHAR(64) NOT NULL', '`service_level` VARCHAR(64) NULL'])
    s = add(s, 'shipment', 'shipped_at', [C])

    # The outbound order a shipment carries: its id and numbers in warehouse-outbound and order-management. One
    # shipment per outbound order: a staged event delivered twice makes no second shipment.
    s = add(s, 'shipment_order', 'outbound_order_ref', ['`outbound_number` VARCHAR(64) NOT NULL', '`order_number` VARCHAR(64) NOT NULL',
                                                        '`fulfillment_number` VARCHAR(64) NOT NULL'])
    s = con(s, 'shipment_order', ['UNIQUE KEY (tenant_id, `outbound_order_ref`)'])

    # Lines: the outbound line (id) and the order line number; item by code; quantities in the base unit (uom),
    # planned = what was picked into the totes.
    s = col(s, 'shipment_line', 'item_ref', V)
    s = add(s, 'shipment_line', 'outbound_line_ref', ['`order_line_number` INT UNSIGNED NOT NULL'])

    # Packages: one per handed-off tote (package_ref = warehouse-outbound's container id, package_code = its barcode).
    # The weight is not known when the tote arrives: it is entered at the pack bench (NULL until then; CHECK weight > 0
    # holds for every weight that is given).
    s = col(s, 'shipment_package', 'weight', 'DECIMAL(20,6) NULL')
    s = col(s, 'shipment_package', 'weight_uom', VN)

    # Carrier booking by the carrier simulator: which carrier service, BOOKED / REFUSED (reason_code, detail) / VOIDED.
    s = add(s, 'carrier_booking', 'booking_reference', ['`carrier_ref` VARCHAR(64) NOT NULL', '`carrier_service_ref` VARCHAR(64) NOT NULL',
                                                       '`reason_code` VARCHAR(64) NULL', '`detail` VARCHAR(1000) NULL',
                                                       '`booked_at` DATETIME(6) NULL'])
    s = con(s, 'carrier_booking', ['KEY (tenant_id, `shipment_id`, `status`)'])

    # Labels: the simulator's label is a short text (no PDF, no object storage yet: object_key stays NULL).
    s = add(s, 'carrier_label', 'object_key', ['`label_text` VARCHAR(2000) NULL'])

    # Manifests per facility and carrier by code. At most one OPEN manifest per facility and carrier: the generated
    # column is set only while OPEN, and NULLs do not clash in a unique key.
    s = col(s, 'carrier_manifest', 'facility_ref', V)
    s = col(s, 'carrier_manifest', 'carrier_ref', V)
    s = add(s, 'carrier_manifest', 'closed_at', ["`open_manifest_key` VARCHAR(130) GENERATED ALWAYS AS "
                                                 "(CASE WHEN `status` = 'OPEN' THEN CONCAT(`facility_ref`, '|', `carrier_ref`) END) STORED"])
    s = con(s, 'carrier_manifest', ['UNIQUE KEY (tenant_id, `open_manifest_key`)', 'KEY (tenant_id, `status`)'])
    # a package is on one manifest only
    s = con(s, 'manifest_package', ['UNIQUE KEY (tenant_id, `package_id`)'])

    # One ship confirmation per shipment (reversals later).
    s = con(s, 'ship_confirmation', ['UNIQUE KEY (tenant_id, `shipment_id`)'])

    s = add(s, 'shipment_status_history', 'actor_subject', ['`reason_code` VARCHAR(64) NULL', C])
    s = add(s, 'shipping_exception', 'status', ['`resolved_at` DATETIME(6) NULL'])

    s = s.replace('-- MySQL 8.0.16+',
                  '-- References to other services hold their codes (facility, owner = legal entity, customer, item, carrier,\n'
                  '-- carrier service); outbound_*_ref and package_ref are ids in warehouse-outbound-service (shipping-service,\n'
                  '-- 2026-12-21). active_package_claim, staging_assignment, shipping_load, load_stop, load_shipment, load_package,\n'
                  '-- loading_task, loading_confirmation, load_verification, trailer_seal, shipping_document, ship_inventory_command,\n'
                  '-- shipment_asn, load_departure, ship_reconciliation and ship_reversal are kept for later.\n'
                  '-- MySQL 8.0.16+', 1)
    open(F, 'w').write(s)
    print('shipping: ok')
