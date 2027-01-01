#!/usr/bin/env python3
"""Customer returns in order-management-service: edits database/scm_returns_db.sql (once), writes its Flyway files
(db/returns) and the JPA entities of the tables in use (package returns). Python standard library only; run again
after changing the schema or an entity here.

    python3 tools/codegen/gen-returns.py
"""
import os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
SQL = ROOT + 'database/scm_returns_db.sql'
S = ROOT + 'platform-services/order-management-service/src/main/'
JAVA = S + 'java/com/rollingstone/scm/ordermanagement/returns/'
RES = S + 'resources/db/returns/'
PLATFORM = '00000000-0000-0000-0000-000000000000'
MARK = '-- Edited 2027-01-01 for order-management-service'

# ------------------------------------------------------------------------------------------------ 1 the schema
s = open(SQL).read()


def table(name):
    m = re.search(r'CREATE TABLE `?' + name + r'`? \(.*?\n\) ENGINE=InnoDB;', s, re.S)
    assert m, name
    return m.group(0)


def edit(name, *pairs):
    global s
    old = new = table(name)
    for a, b in pairs:
        assert new.count(a) == 1, (name, a, new.count(a))
        new = new.replace(a, b)
    s = s.replace(old, new)


if MARK not in s:
    s = s.replace('-- MySQL 8.0.16+', MARK + """ (7114), which owns this database next to scm_order_management_db:
-- order_ref and original_order_line_ref are ids there; every other reference holds the code of its owner. Quantities are in the
-- item's base unit. In use now: return_policy, return_authorization, return_line, return_eligibility, return_approval,
-- return_transport, return_receipt, return_receipt_line, return_serial, return_inspection, return_disposition, return_command,
-- disposal_record, refund_request, refund_line, refund_result, return_status_history. The other tables are kept for later
-- (check lists, repair orders, vendor returns, liquidation, exchanges, risk reviews, exceptions, reconciliation).
-- MySQL 8.0.16+""", 1)
    # codes instead of numbers for what other services own
    for ref in ('customer_ref', 'store_ref', 'item_ref', 'shipment_ref', 'carrier_ref', 'facility_ref', 'lot_ref', 'handling_unit_ref',
                'supplier_ref', 'buyer_ref', 'replacement_item_ref', 'replacement_order_ref'):
        s = s.replace(f'`{ref}` BIGINT UNSIGNED', f'`{ref}` VARCHAR(64)')
    edit('return_policy',
         ('  `policy_code` VARCHAR(100) NOT NULL,\n  `version` INT UNSIGNED NOT NULL,\n  `channel` VARCHAR(64) NOT NULL,\n',
          '  `policy_code` VARCHAR(64) NOT NULL,\n  `policy_name` VARCHAR(200) NOT NULL,\n  `channel` VARCHAR(64) NULL,\n'),
         ('  `rules` JSON NOT NULL,\n  `effective_from` DATETIME(6) NOT NULL,\n  `effective_to` DATETIME(6) NULL,\n',
          '  `auto_approve_limit` DECIMAL(20,6) NOT NULL,\n  `limit_currency` CHAR(3) NOT NULL,\n  `restocking_fee_pct` DECIMAL(5,2) NOT NULL,\n'),
         ('`policy_code`, `version`)', '`policy_code`)'),
         ('CHECK (effective_to IS NULL OR effective_to > effective_from)',
          'CHECK (return_days BETWEEN 1 AND 3650 AND auto_approve_limit >= 0 AND restocking_fee_pct BETWEEN 0 AND 100)'))
    edit('return_authorization',
         ('  `rma_number` VARCHAR(100) NOT NULL,\n  `order_ref` BIGINT UNSIGNED NULL,\n',
          '  `rma_number` VARCHAR(64) NOT NULL,\n  `order_ref` BIGINT UNSIGNED NOT NULL,\n  `order_number` VARCHAR(64) NOT NULL,\n'),
         ('  `requested_at` DATETIME(6) NOT NULL,\n',
          '  `requested_at` DATETIME(6) NOT NULL,\n  `facility_ref` VARCHAR(64) NOT NULL,\n  `owner_ref` VARCHAR(64) NOT NULL,\n'
          '  `currency_code` CHAR(3) NOT NULL,\n  `value_amount` DECIMAL(20,6) NOT NULL,\n  `return_days` INT UNSIGNED NOT NULL,\n'
          '  `restocking_fee_pct` DECIMAL(5,2) NOT NULL,\n  `comment` VARCHAR(1000) NULL,\n  `closed_at` DATETIME(6) NULL,\n'))
    edit('return_line',
         ('  `original_order_line_ref` BIGINT UNSIGNED NULL,\n', '  `original_order_line_ref` BIGINT UNSIGNED NOT NULL,\n  `order_line_number` INT UNSIGNED NOT NULL,\n'),
         ('  `authorized_qty` DECIMAL(20,6) NOT NULL,\n', '  `authorized_qty` DECIMAL(20,6) NOT NULL,\n  `received_qty` DECIMAL(20,6) NOT NULL DEFAULT 0,\n'
          '  `graded_qty` DECIMAL(20,6) NOT NULL DEFAULT 0,\n'),
         ('  `reason_code` VARCHAR(64) NOT NULL,\n', '  `reason_code` VARCHAR(64) NOT NULL,\n  `comment` VARCHAR(1000) NULL,\n'),
         ('authorized_qty BETWEEN 0 AND requested_qty)', 'authorized_qty BETWEEN 0 AND requested_qty\n         AND received_qty BETWEEN 0 AND authorized_qty AND graded_qty BETWEEN 0 AND received_qty)'),
         ('  UNIQUE KEY (tenant_id, `authorization_id`, `line_number`)', '  UNIQUE KEY (tenant_id, `authorization_id`, `line_number`),\n  KEY (tenant_id, `original_order_line_ref`)'))
    edit('return_eligibility', ('  `reason_code` VARCHAR(64) NOT NULL,\n', '  `reason_code` VARCHAR(64) NOT NULL,\n  `detail` VARCHAR(1000) NULL,\n'))
    edit('return_approval', ('  `decided_at` DATETIME(6) NOT NULL,\n', '  `decided_at` DATETIME(6) NOT NULL,\n  `comment` VARCHAR(1000) NULL,\n'))
    edit('return_receipt', ('  `receipt_uuid` BINARY(16) NOT NULL,\n', '  `receipt_uuid` BINARY(16) NOT NULL,\n  `receipt_number` VARCHAR(64) NOT NULL,\n'),
         ('  UNIQUE KEY (tenant_id, `receipt_uuid`)', '  UNIQUE KEY (tenant_id, `receipt_uuid`),\n  UNIQUE KEY (tenant_id, `receipt_number`)'))
    edit('return_receipt_line',
         ('  `handling_unit_ref` VARCHAR(64) NULL,\n  `inventory_command_uuid` BINARY(16) NULL,\n',
          '  `handling_unit_ref` VARCHAR(64) NULL,\n  `location_ref` VARCHAR(64) NOT NULL,\n  `graded_qty` DECIMAL(20,6) NOT NULL DEFAULT 0,\n'
          '  `inventory_balance_ref` BIGINT UNSIGNED NULL,\n'),
         ('  UNIQUE KEY (tenant_id, `inventory_command_uuid`),\n', '  KEY (tenant_id, `status`),\n'),
         ('CHECK (received_qty > 0)', 'CHECK (received_qty > 0 AND graded_qty BETWEEN 0 AND received_qty)'))
    edit('return_serial', ('  `serial_number` VARCHAR(100) NOT NULL,\n', '  `serial_number` VARCHAR(200) NOT NULL,\n  `disposition_id` BIGINT UNSIGNED NULL,\n'))
    edit('return_inspection', ('  `grade` VARCHAR(64) NOT NULL,\n', '  `grade` VARCHAR(64) NOT NULL,\n  `quantity` DECIMAL(20,6) NOT NULL,\n  `comment` VARCHAR(1000) NULL,\n'))
    edit('disposition_command',
         ('CREATE TABLE `disposition_command` (', 'CREATE TABLE `return_command` ('),
         ('  `disposition_id` BIGINT UNSIGNED NOT NULL,\n',
          '  `authorization_id` BIGINT UNSIGNED NOT NULL,\n  `receipt_line_id` BIGINT UNSIGNED NOT NULL,\n  `disposition_id` BIGINT UNSIGNED NULL,\n'),
         ('  `result_ref` BIGINT UNSIGNED NULL,\n',
          '  `quantity` DECIMAL(20,6) NOT NULL,\n  `result_ref` VARCHAR(64) NULL,\n  `on_behalf_of` VARCHAR(255) NULL,\n  `submitted_at` DATETIME(6) NOT NULL,\n'
          '  `confirmed_at` DATETIME(6) NULL,\n  `attempts` INT UNSIGNED NOT NULL DEFAULT 0,\n  `last_error` VARCHAR(1000) NULL,\n  `next_attempt_at` DATETIME(6) NULL,\n'),
         ('  FOREIGN KEY (tenant_id, `disposition_id`)', '  FOREIGN KEY (tenant_id, `authorization_id`) REFERENCES `return_authorization` (tenant_id, id),\n'
          '  FOREIGN KEY (tenant_id, `receipt_line_id`) REFERENCES `return_receipt_line` (tenant_id, id),\n  KEY (`status`, `next_attempt_at`),\n'
          '  FOREIGN KEY (tenant_id, `disposition_id`)'))
    edit('return_disposition', ('  `disposition_type` VARCHAR(64) NOT NULL,\n', '  `disposition_type` VARCHAR(64) NOT NULL,\n  `disposal_method` VARCHAR(64) NULL,\n  `evidence_ref` VARCHAR(255) NULL,\n'))
    edit('disposal_record', ('  `disposed_at` DATETIME(6) NULL,\n', '  `disposed_at` DATETIME(6) NOT NULL,\n'))
    edit('refund_request',
         ('  `refund_uuid` BINARY(16) NOT NULL,\n  `payment_ref` VARCHAR(255) NOT NULL,\n',
          '  `refund_uuid` BINARY(16) NOT NULL,\n  `refund_number` VARCHAR(64) NOT NULL,\n  `receipt_id` BIGINT UNSIGNED NOT NULL,\n  `payment_ref` VARCHAR(255) NULL,\n'),
         ('  `amount` DECIMAL(20,6) NOT NULL,\n',
          '  `calculated_amount` DECIMAL(20,6) NOT NULL,\n  `amount` DECIMAL(20,6) NOT NULL,\n  `decided_by` VARCHAR(255) NULL,\n'
          '  `decided_at` DATETIME(6) NULL,\n  `comment` VARCHAR(1000) NULL,\n'),
         ('  UNIQUE KEY (tenant_id, `refund_uuid`),\n  CHECK (amount > 0)',
          '  FOREIGN KEY (tenant_id, `receipt_id`) REFERENCES `return_receipt` (tenant_id, id),\n  UNIQUE KEY (tenant_id, `refund_uuid`),\n'
          '  UNIQUE KEY (tenant_id, `refund_number`),\n  UNIQUE KEY (tenant_id, `receipt_id`),\n  KEY (tenant_id, `status`),\n'
          '  CHECK (calculated_amount > 0 AND amount BETWEEN 0 AND calculated_amount)'))
    edit('refund_line',
         ('  `tax_amount` DECIMAL(20,6) NOT NULL,\n', '  `tax_amount` DECIMAL(20,6) NOT NULL,\n  `freight_amount` DECIMAL(20,6) NOT NULL,\n  `fee_amount` DECIMAL(20,6) NOT NULL,\n'),
         ('AND tax_amount >= 0)', 'AND tax_amount >= 0 AND freight_amount >= 0 AND fee_amount >= 0)'))
    edit('return_status_history', ('  `occurred_at` DATETIME(6) NOT NULL,\n', '  `occurred_at` DATETIME(6) NOT NULL,\n  `reason_code` VARCHAR(64) NULL,\n  `comment` VARCHAR(1000) NULL,\n'))
    open(SQL, 'w').write(s)
    print('edited', SQL)
else:
    print('already edited', SQL)

# ------------------------------------------------------------------------------------------------ 2 Flyway
os.makedirs(RES, exist_ok=True)
body = re.sub(r'^CREATE DATABASE[^\n]*\n|^USE [^\n]*\n|^SET SESSION time_zone[^\n]*\n', '', s, flags=re.M)
open(RES + 'V1__baseline_returns_schema.sql', 'w').write(
    '-- Rollingstone SCM SaaS | scm_returns_db, owned by order-management-service\n'
    '-- Baseline migration (customer returns) for MySQL 8.0.16+ / 8.4. No destructive statements.\n'
    '-- Identical to database/scm_returns_db.sql without its CREATE DATABASE / USE / SET lines.\n\n' + body)
W = "'system:returns-template (V2)'"
open(RES + 'V2__platform_template.sql', 'w').write(f"""-- Platform template: the return policies every tenant starts with (pseudo-tenant PLATFORM, ACTIVE), copied into each
-- tenant by TemplateProvisioner; tenants change or add their own afterwards. channel NULL = every channel without its own.
INSERT INTO tenant_registry (tenant_id, tenant_code, status, source_version) VALUES ('{PLATFORM}', 'PLATFORM', 'ACTIVE', 0);
INSERT INTO `return_policy` (tenant_id, policy_code, policy_name, channel, return_days, auto_approve_limit, limit_currency, restocking_fee_pct, lifecycle_status, created_by, updated_by) VALUES
  ('{PLATFORM}', 'STANDARD', 'Standard returns: 30 days, no fee', NULL, 30, 500, 'USD', 0, 'ACTIVE', {W}, {W}),
  ('{PLATFORM}', 'B2B', 'Business customers: 14 days, 15 % restocking fee', 'B2B', 14, 1000, 'USD', 15, 'ACTIVE', {W}, {W});
""")


def trig(t, why=''):
    return ''.join(f"CREATE TRIGGER {t}_no_{op.lower()} BEFORE {op} ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n"
                   for op in ('UPDATE', 'DELETE'))


open(RES + 'V3__append_only_history.sql', 'w').write(
    "-- What happened to a return is never rewritten, not even by the service's own database account.\n"
    + trig('return_status_history') + trig('return_approval', ': a decision stands') + trig('return_eligibility', ': how the policy was applied stands')
    + trig('return_inspection', ': an inspection stands') + trig('refund_result', ': what the payment provider answered stands')
    + trig('disposal_record', ': what was destroyed stands'))

open(RES + 'V4__terms_agreed_with_the_customer.sql', 'w').write(
    "-- The return policy agreed with the customer (customer-master) whose days were applied; NULL = the channel's policy alone.\n"
    "ALTER TABLE `return_authorization` ADD COLUMN `customer_policy_code` VARCHAR(64) NULL AFTER `return_days`;\n")

# ------------------------------------------------------------------------------------------------ 3 entities
Q = ('BigDecimal', 'precision = 20, scale = 6')
T = {'str': ('String', None), 'qty': Q, 'pct': ('BigDecimal', 'precision = 5, scale = 2'), 'id': ('Long', None), 'int': ('Integer', 'columnDefinition = "int unsigned"'),
     'at': ('Instant', None), 'uuid': ('byte[]', 'columnDefinition = "binary(16)", length = 16'), 'cur': ('String', 'columnDefinition = "char(3)"')}
# (name, kind[:length], flags): r = given to the constructor and never changed, n = may be null, enum:A,B = a status of its own
E = {
    'ReturnPolicy': ('return_policy', 'How long customers may send goods back, up to which value without asking anyone, and what it costs them. One ACTIVE policy per\n * channel; the one without a channel holds for every channel that has none of its own.', [
        ('code', 'str:64', 'r', 'policy_code'), ('name', 'str:200', '', 'policy_name'), ('channelCode', 'str:64', 'n', 'channel'), ('returnDays', 'int', ''),
        ('autoApproveLimit', 'qty', ''), ('limitCurrency', 'cur', ''), ('restockingFeePct', 'pct', '')], '''
        Optional<ReturnPolicy> findByTenantIdAndCode(String tenantId, String code);

        List<ReturnPolicy> findByTenantIdAndLifecycleStatusOrderById(String tenantId, Lifecycle status);

        boolean existsByTenantIdAndCode(String tenantId, String code);

        @Query("select e from ReturnPolicy e where e.tenantId = :tenantId and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.code) like :q or lower(e.name) like :q)")
        Page<ReturnPolicy> search(@Param("tenantId") String tenantId, @Param("status") Lifecycle status, @Param("q") String q, Pageable pageable);'''),
    'ReturnAuthorization': ('return_authorization', 'A customer return (RMA) of goods shipped on one order, with the policy terms that held when it was requested.\n * REQUESTED waits for an order manager; AUTHORIZED may arrive; RECEIVING: part of it arrived; RECEIVED: nothing more is\n * coming; CLOSED: everything graded, booked in inventory and refunded or decided.', [
        ('rmaNumber', 'str:64', 'r'), ('orderId', 'id', 'r', 'order_ref'), ('orderNumber', 'str:64', 'r'), ('customerRef', 'str:64', 'rn'), ('policyId', 'id', 'r'),
        ('returnType', 'str:64', 'r'), ('status', 'enum:REQUESTED,AUTHORIZED,REJECTED,CANCELLED,RECEIVING,RECEIVED,CLOSED', ''), ('requestedAt', 'at', 'r'),
        ('facilityRef', 'str:64', 'r'), ('ownerRef', 'str:64', 'r'), ('currencyCode', 'cur', 'r'), ('valueAmount', 'qty', 'r'), ('returnDays', 'int', 'r'),
        ('restockingFeePct', 'pct', 'r'), ('comment', 'str:1000', 'rn'), ('customerPolicyCode', 'str:64', 'rn'), ('closedAt', 'at', 'n')], '''
        Optional<ReturnAuthorization> findByTenantIdAndRmaNumber(String tenantId, String rmaNumber);

        List<ReturnAuthorization> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        /** {id, orderId}: what to lock, without loading the return before it is locked. */
        @Query("select e.id, e.orderId from ReturnAuthorization e where e.tenantId = :tenantId and e.rmaNumber = :rma")
        List<Object[]> keys(@Param("tenantId") String tenantId, @Param("rma") String rma);

        @Query("select e.orderId from ReturnAuthorization e where e.id = :id")
        Long orderIdOf(@Param("id") Long id);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from ReturnAuthorization e where e.id = :id")
        ReturnAuthorization lockById(@Param("id") Long id);

        @Query("select e from ReturnAuthorization e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:facility is null or e.facilityRef = :facility)"
                + " and (:q is null or lower(e.rmaNumber) like :q or lower(e.orderNumber) like :q or lower(e.customerRef) like :q"
                + " or exists (select t.id from ReturnTransport t where t.tenantId = e.tenantId and t.authorizationId = e.id and lower(t.trackingNumber) like :q))"
                + " and (:work is null"
                + " or :work = 'APPROVE' and e.status = com.rollingstone.scm.ordermanagement.returns.ReturnAuthorization.Status.REQUESTED"
                + " or :work = 'RECEIVE' and e.status in (com.rollingstone.scm.ordermanagement.returns.ReturnAuthorization.Status.AUTHORIZED, com.rollingstone.scm.ordermanagement.returns.ReturnAuthorization.Status.RECEIVING)"
                + " or :work = 'GRADE' and exists (select l.id from ReturnReceiptLine l, ReturnReceipt r where l.tenantId = e.tenantId and r.id = l.receiptId and r.authorizationId = e.id"
                + "    and l.status = com.rollingstone.scm.ordermanagement.returns.ReturnReceiptLine.Status.IN_STOCK)"
                + " or :work = 'REFUND' and exists (select f.id from RefundRequest f where f.tenantId = e.tenantId and f.authorizationId = e.id"
                + "    and f.status = com.rollingstone.scm.ordermanagement.returns.RefundRequest.Status.PROPOSED)"
                + " or :work = 'FAILED' and exists (select c.id from ReturnCommand c where c.tenantId = e.tenantId and c.authorizationId = e.id"
                + "    and c.status = com.rollingstone.scm.ordermanagement.returns.ReturnCommand.Status.FAILED))")
        Page<ReturnAuthorization> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("facility") String facility,
                                         @Param("q") String q, @Param("work") String work, Pageable pageable);'''),
    'ReturnLine': ('return_line', 'What comes back of one order line, in the item\'s base unit, and why.', [
        ('authorizationId', 'id', 'r'), ('lineNumber', 'int', 'r'), ('orderLineId', 'id', 'r', 'original_order_line_ref'), ('orderLineNumber', 'int', 'r'), ('itemRef', 'str:64', 'r'),
        ('requestedQty', 'qty', 'r'), ('authorizedQty', 'qty', ''), ('receivedQty', 'qty', ''), ('gradedQty', 'qty', ''), ('uom', 'str:64', 'r'), ('reasonCode', 'str:64', 'r'),
        ('comment', 'str:1000', 'rn')], '''
        List<ReturnLine> findByTenantIdAndAuthorizationIdOrderByLineNumber(String tenantId, Long authorizationId);

        List<ReturnLine> findByTenantIdAndAuthorizationIdInOrderById(String tenantId, Collection<Long> authorizationIds);'''),
    'ReturnEligibility': ('return_eligibility', 'What the policy said about a line when the return was requested. Append-only.', [
        ('lineId', 'id', 'r'), ('evaluationUuid', 'uuid', 'r'), ('result', 'str:64', 'r'), ('reasonCode', 'str:64', 'r'), ('detail', 'str:1000', 'rn'), ('evaluatedAt', 'at', 'r')], '''
        List<ReturnEligibility> findByTenantIdAndLineIdInOrderById(String tenantId, Collection<Long> lineIds);'''),
    'ReturnApproval': ('return_approval', 'Who authorized or rejected the return: a person, or the policy itself. Append-only.', [
        ('authorizationId', 'id', 'r'), ('stage', 'int', 'r'), ('decision', 'str:64', 'r'), ('approver', 'str:255', 'r'), ('decidedAt', 'at', 'r'), ('comment', 'str:1000', 'rn')], '''
        List<ReturnApproval> findByTenantIdAndAuthorizationIdOrderById(String tenantId, Long authorizationId);'''),
    'ReturnTransport': ('return_transport', 'The parcel the customer sends back, as they told us: carrier and tracking number.', [
        ('authorizationId', 'id', 'r'), ('carrierRef', 'str:64', 'n'), ('trackingNumber', 'str:100', 'n'), ('status', 'str:64', '')], '''
        Optional<ReturnTransport> findByTenantIdAndAuthorizationId(String tenantId, Long authorizationId);'''),
    'ReturnReceipt': ('return_receipt', 'One arrival of returned goods at a facility.', [
        ('authorizationId', 'id', 'r'), ('receiptUuid', 'uuid', 'r'), ('receiptNumber', 'str:64', 'r'), ('facilityRef', 'str:64', 'r'), ('receivedAt', 'at', 'r'),
        ('status', 'enum:RECEIVED,GRADED,WITHDRAWN', '')], '''
        List<ReturnReceipt> findByTenantIdAndAuthorizationIdOrderById(String tenantId, Long authorizationId);'''),
    'ReturnReceiptLine': ('return_receipt_line', 'Goods of one line that arrived, and where they were put down. SENDING until inventory has them in stock (status RETURNED),\n * IN_STOCK while they wait for grading, GRADED when every unit has a disposition, FAILED when inventory refused them, WITHDRAWN when such an arrival was\n * taken back because it was entered wrongly.', [
        ('receiptId', 'id', 'r'), ('lineId', 'id', 'r'), ('receivedQty', 'qty', 'r'), ('gradedQty', 'qty', ''), ('lotRef', 'str:64', 'n'), ('locationRef', 'str:64', ''),
        ('balanceRef', 'id', 'n', 'inventory_balance_ref'), ('status', 'enum:SENDING,IN_STOCK,GRADED,FAILED,WITHDRAWN', '')], '''
        List<ReturnReceiptLine> findByTenantIdAndReceiptIdOrderById(String tenantId, Long receiptId);

        Optional<ReturnReceiptLine> findByTenantIdAndId(String tenantId, Long id);

        long countByTenantIdAndStatus(String tenantId, Status status);

        /** Where returned goods were put down last at a facility: the place the next arrival is suggested for. */
        @Query("select l.locationRef from ReturnReceiptLine l, ReturnReceipt r where l.tenantId = :tenantId and r.id = l.receiptId and r.facilityRef = :facility"
                + " and l.balanceRef is not null order by l.id desc")
        List<String> lastLocations(@Param("tenantId") String tenantId, @Param("facility") String facility, Pageable pageable);'''),
    'ReturnSerial': ('return_serial', 'A serial number that came back, and the disposition it went into.', [
        ('receiptLineId', 'id', 'r'), ('itemRef', 'str:64', 'r'), ('serialNumber', 'str:200', 'r'), ('dispositionId', 'id', 'n')], '''
        List<ReturnSerial> findByTenantIdAndReceiptLineIdOrderById(String tenantId, Long receiptLineId);

        List<ReturnSerial> findByTenantIdAndDispositionIdOrderById(String tenantId, Long dispositionId);

        /** Which of these units came back on this order line already, on another arrival than {@code except}. */
        @Query("select s.serialNumber from ReturnSerial s, ReturnReceiptLine r, ReturnLine l where s.tenantId = :tenantId and r.id = s.receiptLineId"
                + " and l.id = r.lineId and l.orderLineId = :orderLine and r.status <> com.rollingstone.scm.ordermanagement.returns.ReturnReceiptLine.Status.WITHDRAWN"
                + " and r.id <> :except and s.serialNumber in :units")
        List<String> cameBack(@Param("tenantId") String tenantId, @Param("orderLine") Long orderLine, @Param("except") Long except, @Param("units") List<String> units);'''),
    'ReturnInspection': ('return_inspection', 'Somebody looked at returned goods and gave them a grade (A as new ... D unusable). Append-only.', [
        ('receiptLineId', 'id', 'r'), ('inspectionUuid', 'uuid', 'r'), ('inspectedAt', 'at', 'r'), ('inspector', 'str:255', 'r'), ('grade', 'str:64', 'r'), ('quantity', 'qty', 'r'),
        ('comment', 'str:1000', 'rn'), ('status', 'str:64', 'r')], '''
        List<ReturnInspection> findByTenantIdAndReceiptLineIdInOrderById(String tenantId, Collection<Long> receiptLineIds);'''),
    'ReturnDisposition': ('return_disposition', 'What happens to graded goods; DONE once inventory has booked it, REPLACED when inventory refused it and\n * somebody decided again.', [
        ('receiptLineId', 'id', 'r'), ('inspectionId', 'id', 'r'), ('dispositionUuid', 'uuid', 'r'), ('dispositionType', 'enum:RESTOCK,REPAIR,RETURN_TO_VENDOR,SCRAP', 'r'),
        ('quantity', 'qty', 'r'), ('disposalMethod', 'str:64', 'rn'), ('evidenceRef', 'str:255', 'rn'), ('status', 'enum:SENDING,DONE,FAILED,REPLACED', '')], '''
        List<ReturnDisposition> findByTenantIdAndReceiptLineIdInOrderById(String tenantId, Collection<Long> receiptLineIds);

        Optional<ReturnDisposition> findByTenantIdAndId(String tenantId, Long id);'''),
    'ReturnCommand': ('return_command', 'The command log of returns to inventory-service, written in the same transaction as the change: RECEIVE (into status RETURNED),\n * REGRADE (into the status of the disposition), SCRAP (off hand). command_uuid is the Idempotency-Key, so resending is safe.', [
        ('authorizationId', 'id', 'r'), ('receiptLineId', 'id', 'r'), ('dispositionId', 'id', 'rn'), ('commandUuid', 'uuid', 'r'), ('targetDomain', 'str:64', 'r'),
        ('operation', 'enum:RECEIVE,REGRADE,SCRAP', 'r'), ('quantity', 'qty', 'r'), ('onBehalfOf', 'str:255', 'rn'), ('submittedAt', 'at', 'r'),
        ('status', 'enum:PENDING,CONFIRMED,FAILED,REPLACED', ''), ('resultRef', 'str:64', 'n'), ('confirmedAt', 'at', 'n'), ('attempts', 'int', ''), ('lastError', 'str:1000', 'n'),
        ('nextAttemptAt', 'at', 'n')], '''
        List<ReturnCommand> findByTenantIdAndAuthorizationIdOrderById(String tenantId, Long authorizationId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @Query("select e.authorizationId from ReturnCommand e where e.id = :id")
        Long authorizationIdOf(@Param("id") Long id);

        @Query("select e.id from ReturnCommand e where e.authorizationId = :authorizationId and e.status = :status order by e.id")
        List<Long> idsOf(@Param("authorizationId") Long authorizationId, @Param("status") Status status);

        /** Commands still to send, oldest first, across tenants (the dispatcher's work list). */
        @Query("select e.id from ReturnCommand e where e.status = :status and (e.nextAttemptAt is null or e.nextAttemptAt <= :now) order by e.id")
        List<Long> due(@Param("status") Status status, @Param("now") Instant now, Pageable pageable);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from ReturnCommand e where e.id = :id")
        ReturnCommand lockById(@Param("id") Long id);'''),
    'DisposalRecord': ('disposal_record', 'How scrapped goods were destroyed. Append-only.', [
        ('dispositionId', 'id', 'r'), ('disposalUuid', 'uuid', 'r'), ('method', 'str:64', 'r'), ('evidenceRef', 'str:255', 'rn'), ('quantity', 'qty', 'r'), ('disposedAt', 'at', 'r')], '''
        Optional<DisposalRecord> findByTenantIdAndDispositionId(String tenantId, Long dispositionId);'''),
    'RefundRequest': ('refund_request', 'The money for one receipt: worked out when everything on it is graded, then decided by a person who did not request the return.', [
        ('authorizationId', 'id', 'r'), ('refundUuid', 'uuid', 'r'), ('refundNumber', 'str:64', 'r'), ('receiptId', 'id', 'r'), ('currency', 'cur', 'r'),
        ('calculatedAmount', 'qty', 'r'), ('amount', 'qty', ''), ('status', 'enum:PROPOSED,PAID,REJECTED', ''), ('paymentRef', 'str:255', 'n'), ('decidedBy', 'str:255', 'n'),
        ('decidedAt', 'at', 'n'), ('comment', 'str:1000', 'n')], '''
        List<RefundRequest> findByTenantIdAndAuthorizationIdOrderById(String tenantId, Long authorizationId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @Query("select e.id, e.authorizationId from RefundRequest e where e.tenantId = :tenantId and e.refundNumber = :number")
        List<Object[]> keys(@Param("tenantId") String tenantId, @Param("number") String number);

        /** Base units of an order line that a refund (proposed or paid) already covers, over all its returns. */
        @Query("select coalesce(sum(l.quantity), 0) from RefundLine l, RefundRequest r, ReturnLine x where l.tenantId = :tenantId and r.id = l.refundId and x.id = l.lineId"
                + " and x.orderLineId = :orderLineId and r.status <> com.rollingstone.scm.ordermanagement.returns.RefundRequest.Status.REJECTED")
        BigDecimal refundedQty(@Param("tenantId") String tenantId, @Param("orderLineId") Long orderLineId);'''),
    'RefundLine': ('refund_line', 'The refund of one return line: goods after discount, tax and freight, less the restocking fee.', [
        ('refundId', 'id', 'r'), ('lineId', 'id', 'r'), ('quantity', 'qty', 'r'), ('amount', 'qty', 'r'), ('taxAmount', 'qty', 'r'), ('freightAmount', 'qty', 'r'), ('feeAmount', 'qty', 'r')], '''
        List<RefundLine> findByTenantIdAndRefundIdOrderById(String tenantId, Long refundId);'''),
    'RefundResult': ('refund_result', 'What the payment provider answered. Append-only.', [
        ('refundId', 'id', 'r'), ('eventUuid', 'uuid', 'r'), ('providerReference', 'str:100', 'rn'), ('result', 'str:64', 'r'), ('occurredAt', 'at', 'r')], '''
        List<RefundResult> findByTenantIdAndRefundIdOrderById(String tenantId, Long refundId);'''),
    'ReturnStatusHistory': ('return_status_history', 'Every status a return had. Append-only.', [
        ('authorizationId', 'id', 'r'), ('eventUuid', 'uuid', 'r'), ('fromStatus', 'str:64', 'rn'), ('toStatus', 'str:64', 'r'), ('occurredAt', 'at', 'r'), ('reasonCode', 'str:64', 'rn'),
        ('comment', 'str:1000', 'rn')], '''
        List<ReturnStatusHistory> findByTenantIdAndAuthorizationIdOrderById(String tenantId, Long authorizationId);'''),
}

snake = lambda n: re.sub(r'(?<!^)([A-Z])', r'_\1', n).lower()
os.makedirs(JAVA, exist_ok=True)
for name, (tab, doc, fields, repo) in E.items():
    decl, ctor, assign, acc, enums = [], [], [], [], []
    for f in fields:
        prop, kind, flags = f[0], f[1], f[2]
        col = f[3] if len(f) > 3 else snake(prop)
        fixed, null = 'r' in flags, 'n' in flags
        attrs = [f'name = "{col}"'] + ([] if null else ['nullable = false']) + (['updatable = false'] if fixed else [])
        ann = ''
        if kind.startswith('enum:'):
            typ = {'status': 'Status', 'operation': 'Operation'}.get(prop, 'Type')
            enums.append(f"    public enum {typ} {{ {kind[5:].replace(',', ', ')} }}\n")
            ann = '    @Enumerated(EnumType.STRING)\n    @JdbcTypeCode(SqlTypes.VARCHAR)\n'
            attrs.append('length = 64')
        elif kind.startswith('str:'):
            typ = 'String'
            attrs.append('length = ' + kind[4:])
        else:
            typ, extra = T[kind]
            attrs += [extra] if extra else []
        decl.append(f"{ann}    @Column({', '.join(attrs)})\n    private {typ} {prop};\n")
        cap = prop[0].upper() + prop[1:]
        acc.append(f'    public {typ} get{cap}() {{ return {prop}; }}')
        if fixed:
            ctor.append(f'{typ} {prop}')
            assign.append(f'        this.{prop} = {prop};')
        else:
            acc.append(f'    public void set{cap}({typ} {prop}) {{ this.{prop} = {prop}; }}')
    java = f"""package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * {doc}
 */
@Entity
@Table(name = "{tab}", catalog = "scm_returns_db")
public class {name} extends GovernedEntity {{

{chr(10).join(enums)}{chr(10) if enums else ''}{chr(10).join(decl)}
    protected {name}() {{
    }}

    public {name}(String tenantId, {', '.join(ctor)}) {{
        super(tenantId);
{chr(10).join(assign)}
    }}

{chr(10).join(acc)}

    public interface Repository extends GovernedRepository<{name}> {{{repo}
    }}
}}
"""
    head, rest = java.split('/**\n', 1)
    for imp in re.findall(r'^import .*?\.(\w+);\n', head, re.M):
        if not re.search(r'\b' + imp + r'\b', rest):
            head = re.sub(r'^import [^\n]*\.' + imp + r';\n', '', head, flags=re.M)
    head = re.sub(r'\n{3,}', '\n\n', head)
    open(JAVA + name + '.java', 'w').write(head + '/**\n' + rest)
print(len(E), 'entities written to', JAVA)
