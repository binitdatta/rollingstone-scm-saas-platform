"""Schema edits for inbound-service (codes as references, command-log columns, governed inbound order type)."""
import os, re, sys
D = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/' + 'database/'

def block(s, t):
    m = re.search(r'CREATE TABLE `?%s`? \(.*?\n\) ENGINE=InnoDB;' % t, s, re.S)
    assert m, t
    return m

def col(s, t, name, newdef):
    m = block(s, t); b = m.group(0)
    b2, n = re.subn(r'\n  `%s` [^\n]*?,\n' % name, '\n  `%s` %s,\n' % (name, newdef), b, count=1)
    assert n == 1, (t, name)
    return s[:m.start()] + b2 + s[m.end():]

def add(s, t, after, lines):
    m = block(s, t); b = m.group(0)
    i = b.index('\n  `%s` ' % after); j = b.index('\n', i + 1)
    b2 = b[:j] + ''.join('\n  ' + l + ',' for l in lines) + b[j:]
    return s[:m.start()] + b2 + s[m.end():]

def con(s, t, lines):
    m = block(s, t); b = m.group(0)
    i = b.rindex('\n) ENGINE=InnoDB;')
    b2 = b[:i] + ''.join(',\n  ' + l for l in lines) + b[i:]
    return s[:m.start()] + b2 + s[m.end():]

V = 'VARCHAR(64) NOT NULL'; VN = 'VARCHAR(64) NULL'
s = open(D + 'scm_asn_db.sql').read()
if 'supplier_ref` VARCHAR' not in s:
    for c in ('supplier_ref', 'supplier_site_ref', 'destination_facility_ref'):
        s = col(s, 'asn_header', c, V)
    s = col(s, 'asn_header', 'carrier_ref', VN)
    s = col(s, 'asn_line', 'item_ref', V)
    s = s.replace('-- MySQL 8.0.16+', '-- References to other services hold their codes (supplier, site, facility, carrier, item); po_ref is the\n-- purchase order id, po_line_ref / po_schedule_ref its line and schedule numbers (inbound-service, 2026-12-19).\n-- MySQL 8.0.16+', 1)
    open(D + 'scm_asn_db.sql', 'w').write(s)

s = open(D + 'scm_inbound_db.sql').read()
if 'inbound_order_type' not in s:
    TYPE = '''-- Governed setup: a kind of inbound order and the receiving rules it follows (inbound-service, 2026-12-19).
-- requires_asn: receipts only against an advance shipping notice; putaway_required: received stock gets putaway tasks.
CREATE TABLE `inbound_order_type` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `code` VARCHAR(64) NOT NULL,
  `name` VARCHAR(200) NOT NULL,
  `requires_asn` TINYINT UNSIGNED NOT NULL,
  `putaway_required` TINYINT UNSIGNED NOT NULL,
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
  UNIQUE KEY (tenant_id, `code`),
  CHECK (requires_asn IN (0,1) AND putaway_required IN (0,1))
) ENGINE=InnoDB;

'''
    i = s.index('CREATE TABLE `inbound_order` (')
    i = s.rindex('\n\n', 0, i) + 2
    s = s[:i] + TYPE + s[i:]
    s = col(s, 'inbound_order', 'facility_ref', V)
    s = col(s, 'inbound_order', 'supplier_ref', VN)
    s = add(s, 'inbound_order', 'inbound_number', ['`order_type_id` BIGINT UNSIGNED NOT NULL', '`source_number` VARCHAR(64) NOT NULL'])
    s = con(s, 'inbound_order', ['FOREIGN KEY (tenant_id, `order_type_id`) REFERENCES `inbound_order_type` (tenant_id, id)'])
    s = col(s, 'inbound_order_line', 'item_ref', V)
    s = col(s, 'inbound_order_line', 'owner_ref', V)
    s = add(s, 'inbound_order_line', 'po_schedule_ref', ['`po_number` VARCHAR(64) NULL', '`asn_line_ref` BIGINT UNSIGNED NULL',
                                                          '`over_receipt_pct` DECIMAL(7,4) NOT NULL DEFAULT 0'])
    s = col(s, 'receipt', 'dock_ref', VN)
    s = col(s, 'receipt_line', 'receiving_location_ref', V)
    RETRY = ['`attempts` INT UNSIGNED NOT NULL DEFAULT 0', '`last_error` VARCHAR(1000) NULL', '`next_attempt_at` DATETIME(6) NULL']
    s = add(s, 'receipt_inventory_command', 'confirmed_at', ['`target_reference` VARCHAR(64) NULL'] + RETRY)
    s = con(s, 'receipt_inventory_command', ['KEY (tenant_id, `status`, `next_attempt_at`)'])
    s = col(s, 'putaway_work', 'source_location_ref', V)
    s = col(s, 'putaway_work', 'destination_location_ref', VN)
    s = add(s, 'putaway_work', 'status', ['`work_number` VARCHAR(64) NOT NULL', '`balance_ref` BIGINT UNSIGNED NULL'])
    s = con(s, 'putaway_work', ['UNIQUE KEY (tenant_id, `work_number`)'])
    s = add(s, 'putaway_confirmation', 'confirmed_at', ['`destination_location_ref` VARCHAR(64) NOT NULL'] + RETRY)
    s = con(s, 'putaway_confirmation', ['KEY (tenant_id, `status`, `next_attempt_at`)'])
    s = s.replace('-- MySQL 8.0.16+', '-- References to other services hold their codes (facility, supplier, item, owner, dock, locations); ids for\n-- records with no code (ASN, purchase order, inventory transaction and balance). inbound-service, 2026-12-19.\n-- MySQL 8.0.16+', 1)
    open(D + 'scm_inbound_db.sql', 'w').write(s)
print('ok')
