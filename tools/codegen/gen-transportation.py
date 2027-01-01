#!/usr/bin/env python3
"""Transportation in shipping-service: edits database/scm_transportation_execution_db.sql (once), writes its Flyway files
(db/transport) and the JPA entities of the tables in use (package transport). Python standard library only; run again
after changing the schema or an entity here.

    python3 tools/codegen/gen-transportation.py
"""
import os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..')) + '/'
SQL = ROOT + 'database/scm_transportation_execution_db.sql'
S = ROOT + 'platform-services/shipping-service/src/main/'
JAVA = S + 'java/com/rollingstone/scm/shipping/transport/'
RES = S + 'resources/db/transport/'
PLATFORM = '00000000-0000-0000-0000-000000000000'
MARK = '-- Edited 2027-01-01 for shipping-service'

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
    assert '-- MySQL 8.0.16+' in s
    s = s.replace('-- MySQL 8.0.16+', MARK + """ (7116), which owns this database next to scm_shipping_db: shipment_ref and
-- package_ref are ids there; every other reference holds the code of its owner. Days agreed with carriers and receivers are DATEs
-- (local days). In use now: transport_load, load_stop, transport_shipment, load_package, tender, tracking_event,
-- proof_of_delivery, pod_shipment, transport_discrepancy, freight_invoice, load_status_history. The other tables are kept for later.
-- MySQL 8.0.16+""", 1)
    for ref in ('facility_ref', 'carrier_ref'):
        s = s.replace(f'`{ref}` BIGINT UNSIGNED', f'`{ref}` VARCHAR(64)')
    edit('transport_load',
         ('`planning_load_ref` BIGINT UNSIGNED NOT NULL', '`planning_load_ref` BIGINT UNSIGNED NULL'),
         ('`load_number` VARCHAR(100)', '`load_number` VARCHAR(64)'),
         ('  `mode` VARCHAR(64) NOT NULL,\n', '  `destination_zone` VARCHAR(64) NOT NULL,\n  `mode` VARCHAR(64) NULL,\n'),
         ('  `carrier_ref` VARCHAR(64) NULL,\n', '  `carrier_ref` VARCHAR(64) NULL,\n  `carrier_service_ref` VARCHAR(64) NULL,\n'
          '  `carrier_reference` VARCHAR(100) NULL,\n  `agreed_cost` DECIMAL(20,6) NULL,\n  `currency` CHAR(3) NULL,\n'),
         ('  `planned_pickup` DATETIME(6) NOT NULL,\n  `planned_delivery` DATETIME(6) NOT NULL,\n',
          '  `weight_kg` DECIMAL(20,6) NOT NULL,\n  `pallet_count` INT UNSIGNED NULL,\n  `planned_pickup` DATE NOT NULL,\n  `planned_delivery` DATE NULL,\n'
          '  `expected_delivery` DATE NULL,\n  `delivered_on` DATE NULL,\n  `departed_at` DATETIME(6) NULL,\n  `trailer_number` VARCHAR(64) NULL,\n'
          '  `seal_number` VARCHAR(64) NULL,\n'),
         ('CHECK (planned_delivery >= planned_pickup)', 'CHECK (planned_delivery IS NULL OR planned_delivery >= planned_pickup),\n  CHECK (weight_kg > 0)'))
    edit('load_stop',
         ('  `planned_arrival` DATETIME(6) NOT NULL,\n  `planned_departure` DATETIME(6) NOT NULL,\n  `actual_arrival` DATETIME(6) NULL,\n'
          '  `actual_departure` DATETIME(6) NULL,\n', '  `delivered_on` DATE NULL,\n'),
         (',\n  CHECK (planned_departure >= planned_arrival AND (actual_departure IS NULL OR actual_arrival IS NOT NULL AND actual_departure >= actual_arrival))', ''))
    edit('transport_shipment',
         ('  `shipment_ref` BIGINT UNSIGNED NOT NULL,\n', '  `load_id` BIGINT UNSIGNED NOT NULL,\n  `stop_id` BIGINT UNSIGNED NOT NULL,\n'
          '  `shipment_ref` BIGINT UNSIGNED NOT NULL,\n  `shipment_number` VARCHAR(64) NOT NULL,\n  `order_number` VARCHAR(64) NOT NULL,\n'
          '  `package_count` INT UNSIGNED NOT NULL,\n'),
         ('  `tracking_number` VARCHAR(100) NULL,\n', ''), ('  KEY (tenant_id, `tracking_number`),\n', ''),
         ('`volume_m3` DECIMAL(20,6) NOT NULL,\n', "`volume_m3` DECIMAL(20,6) NULL,\n  `live_shipment_key` BIGINT UNSIGNED GENERATED ALWAYS AS (IF(`status` = 'REMOVED', NULL, `shipment_ref`)) STORED,\n"),
         ('  UNIQUE KEY (tenant_id, `source_domain`, `shipment_ref`),\n', '  FOREIGN KEY (tenant_id, `load_id`) REFERENCES `transport_load` (tenant_id, id),\n'
          '  FOREIGN KEY (tenant_id, `stop_id`) REFERENCES `load_stop` (tenant_id, id),\n  UNIQUE KEY uq_one_load_per_shipment (tenant_id, `source_domain`, `live_shipment_key`),\n'
          '  KEY (tenant_id, `shipment_ref`),\n'),
         ('CHECK (weight_kg >= 0 AND volume_m3 >= 0)', 'CHECK (weight_kg > 0 AND package_count > 0)'))
    governed = re.search(r"  lifecycle_status ENUM.*?  KEY ix_tenant_lifecycle \(tenant_id, lifecycle_status, id\),\n  FOREIGN KEY \(tenant_id\) REFERENCES tenant_registry\(tenant_id\),\n",
                         table('transport_load'), re.S).group(0)
    package = """CREATE TABLE `load_package` (
  tenant_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `load_id` BIGINT UNSIGNED NOT NULL,
  `transport_shipment_id` BIGINT UNSIGNED NOT NULL,
  `package_ref` BIGINT UNSIGNED NOT NULL,
  `package_code` VARCHAR(100) NOT NULL,
  `loaded_at` DATETIME(6) NOT NULL,
""" + governed + """  FOREIGN KEY (tenant_id, `load_id`) REFERENCES `transport_load` (tenant_id, id),
  FOREIGN KEY (tenant_id, `transport_shipment_id`) REFERENCES `transport_shipment` (tenant_id, id),
  UNIQUE KEY (tenant_id, `load_id`, `package_ref`)
) ENGINE=InnoDB;"""
    s = s.replace(table('transport_shipment'), table('transport_shipment') + '\n' + package)
    edit('tender',
         ('  `carrier_ref` VARCHAR(64) NOT NULL,\n', '  `carrier_ref` VARCHAR(64) NOT NULL,\n  `carrier_service_ref` VARCHAR(64) NOT NULL,\n  `mode` VARCHAR(64) NOT NULL,\n'),
         ('  `response_due` DATETIME(6) NOT NULL,\n', '  `quote` JSON NOT NULL,\n  `planned_delivery` DATE NOT NULL,\n  `response_due` DATETIME(6) NOT NULL,\n  `answered_at` DATETIME(6) NULL,\n'
          '  `answered_by` VARCHAR(255) NULL,\n  `carrier_reference` VARCHAR(100) NULL,\n  `reason` VARCHAR(1000) NULL,\n'),
         ('  lifecycle_status ENUM', "  `open_load_key` BIGINT UNSIGNED GENERATED ALWAYS AS (IF(`status` IN ('OFFERED','ACCEPTED'), `load_id`, NULL)) STORED,\n  lifecycle_status ENUM"),
         ('  UNIQUE KEY (tenant_id, `tender_uuid`),\n', '  UNIQUE KEY (tenant_id, `tender_uuid`),\n  UNIQUE KEY uq_one_open_tender (tenant_id, `open_load_key`),\n'))
    edit('tracking_event', ('  `payload` JSON NULL,\n', '  `payload` JSON NULL,\n  `place` VARCHAR(200) NULL,\n  `expected_delivery` DATE NULL,\n  `comment` VARCHAR(1000) NULL,\n'))
    edit('proof_of_delivery',
         ('  `received_at` DATETIME(6) NOT NULL,\n  `recipient_ref` VARCHAR(100) NULL,\n', '  `received_on` DATE NOT NULL,\n  `received_by` VARCHAR(200) NOT NULL,\n  `comment` VARCHAR(1000) NULL,\n'),
         ('  UNIQUE KEY (tenant_id, `pod_uuid`)', '  UNIQUE KEY (tenant_id, `pod_uuid`),\n  UNIQUE KEY (tenant_id, `stop_id`)'))
    edit('pod_shipment',
         ('  `leg_id` BIGINT UNSIGNED NOT NULL,\n', '  `transport_shipment_id` BIGINT UNSIGNED NOT NULL,\n'),
         ('  `refused_packages` INT UNSIGNED NOT NULL,\n', '  `refused_packages` INT UNSIGNED NOT NULL,\n  `missing_packages` INT UNSIGNED NOT NULL,\n'),
         ('FOREIGN KEY (tenant_id, `leg_id`) REFERENCES `shipment_leg`', 'FOREIGN KEY (tenant_id, `transport_shipment_id`) REFERENCES `transport_shipment`'),
         ('UNIQUE KEY (tenant_id, `pod_id`, `leg_id`)', 'UNIQUE KEY (tenant_id, `transport_shipment_id`)'))
    edit('transport_discrepancy',
         ('  `leg_id` BIGINT UNSIGNED NOT NULL,\n  `pod_id` BIGINT UNSIGNED NULL,\n',
          '  `load_id` BIGINT UNSIGNED NOT NULL,\n  `transport_shipment_id` BIGINT UNSIGNED NOT NULL,\n  `pod_id` BIGINT UNSIGNED NOT NULL,\n'),
         ('  `quantity` DECIMAL(20,6) NOT NULL,\n  `uom` VARCHAR(64) NOT NULL,\n  `detail` VARCHAR(1000) NOT NULL,\n', '  `packages` INT UNSIGNED NOT NULL,\n'),
         ('  `status` VARCHAR(64) NOT NULL,\n', '  `status` VARCHAR(64) NOT NULL,\n  `resolution` VARCHAR(1000) NULL,\n  `resolved_at` DATETIME(6) NULL,\n'),
         ('FOREIGN KEY (tenant_id, `leg_id`) REFERENCES `shipment_leg` (tenant_id, id)',
          'FOREIGN KEY (tenant_id, `load_id`) REFERENCES `transport_load` (tenant_id, id),\n  FOREIGN KEY (tenant_id, `transport_shipment_id`) REFERENCES `transport_shipment` (tenant_id, id)'),
         ('KEY (tenant_id, `leg_id`, `status`)', 'KEY (tenant_id, `load_id`, `status`)'), ('CHECK (quantity > 0)', 'CHECK (packages > 0)'))
    edit('load_status_history', ('  `reason` VARCHAR(64) NULL,\n', '  `reason` VARCHAR(64) NULL,\n  `comment` VARCHAR(1000) NULL,\n'))
    edit('freight_invoice_projection',
         ('CREATE TABLE `freight_invoice_projection`', 'CREATE TABLE `freight_invoice`'),
         ('  `invoice_ref` BIGINT UNSIGNED NOT NULL,\n', '  `carrier_ref` VARCHAR(64) NOT NULL,\n  `invoice_number` VARCHAR(64) NOT NULL,\n'),
         ('  `source_version` BIGINT UNSIGNED NOT NULL,\n', '  `agreed_amount` DECIMAL(20,6) NOT NULL,\n  `reason` VARCHAR(1000) NOT NULL,\n  `decided_by` VARCHAR(255) NULL,\n'
          '  `decided_at` DATETIME(6) NULL,\n  `comment` VARCHAR(1000) NULL,\n'
          "  `live_load_key` BIGINT UNSIGNED GENERATED ALWAYS AS (IF(`status` = 'DISPUTED', NULL, `load_id`)) STORED,\n"),
         ('UNIQUE KEY (tenant_id, `load_id`, `invoice_ref`)', 'UNIQUE KEY uq_invoice_once (tenant_id, `carrier_ref`, `invoice_number`),\n'
          '  UNIQUE KEY uq_one_live_invoice (tenant_id, `live_load_key`),\n  CHECK (amount > 0)'))
    open(SQL, 'w').write(s)
    print('edited', SQL)
else:
    print('already edited', SQL)

# ------------------------------------------------------------------------------------------------ 2 Flyway
os.makedirs(RES, exist_ok=True)
body = re.sub(r'^CREATE DATABASE[^\n]*\n|^USE [^\n]*\n|^SET SESSION time_zone[^\n]*\n', '', s, flags=re.M)
open(RES + 'V1__baseline_transportation_schema.sql', 'w').write(
    '-- Rollingstone SCM SaaS | scm_transportation_execution_db, owned by shipping-service\n'
    '-- Baseline migration (truck loads, tenders, delivery, freight invoices) for MySQL 8.0.16+ / 8.4. No destructive statements.\n'
    '-- Identical to database/scm_transportation_execution_db.sql without its CREATE DATABASE / USE / SET lines.\n\n' + body)


def trig(t, why=''):
    return ''.join(f"CREATE TRIGGER {t}_no_{op.lower()} BEFORE {op} ON {t} FOR EACH ROW\n  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '{t} is append-only{why}';\n"
                   for op in ('UPDATE', 'DELETE'))


open(RES + 'V2__append_only_history.sql', 'w').write(
    "-- What happened to a load is never rewritten, not even by the service's own database account.\n"
    + trig('load_status_history') + trig('tracking_event', ': what the carrier reported stands') + trig('proof_of_delivery', ': a signed delivery stands')
    + trig('pod_shipment', ': what the receiver counted stands'))

# ------------------------------------------------------------------------------------------------ 3 entities
Q = ('BigDecimal', 'precision = 20, scale = 6')
T = {'str': ('String', None), 'qty': Q, 'id': ('Long', None), 'int': ('Integer', 'columnDefinition = "int unsigned"'), 'day': ('LocalDate', None),
     'at': ('Instant', None), 'uuid': ('byte[]', 'columnDefinition = "binary(16)", length = 16'), 'cur': ('String', 'columnDefinition = "char(3)"'),
     'json': ('String', 'columnDefinition = "json"')}
# (name, kind[:length], flags): r = given to the constructor and never changed, n = may be null, enum:A,B = a status of its own
E = {
    'TransportLoad': ('transport_load', 'One truck (or a part of one) that takes shipments of a facility to one delivery area. PLANNED: no carrier yet; TENDERED: offered,\n * waiting for the answer; BOOKED: a carrier accepted; LOADING: packages are on the truck; IN_TRANSIT; DELIVERED: every stop signed;\n * CLOSED: nothing open and the freight invoice approved; CANCELLED.', [
        ('loadNumber', 'str:64', 'r'), ('facilityRef', 'str:64', 'r'), ('destinationZone', 'str:64', 'r'), ('mode', 'str:64', 'n'), ('carrierRef', 'str:64', 'n'),
        ('carrierServiceRef', 'str:64', 'n'), ('carrierReference', 'str:100', 'n'), ('agreedCost', 'qty', 'n'), ('currency', 'cur', 'n'),
        ('status', 'enum:PLANNED,TENDERED,BOOKED,LOADING,IN_TRANSIT,DELIVERED,CLOSED,CANCELLED', ''), ('weightKg', 'qty', ''), ('palletCount', 'int', 'n'),
        ('plannedPickup', 'day', ''), ('plannedDelivery', 'day', 'n'), ('expectedDelivery', 'day', 'n'), ('deliveredOn', 'day', 'n'), ('departedAt', 'at', 'n'),
        ('trailerNumber', 'str:64', 'n'), ('sealNumber', 'str:64', 'n')], """
        Optional<TransportLoad> findByTenantIdAndLoadNumber(String tenantId, String loadNumber);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @Query("select e.id from TransportLoad e where e.tenantId = :tenantId and e.loadNumber = :number")
        Optional<Long> idOf(@Param("tenantId") String tenantId, @Param("number") String number);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from TransportLoad e where e.id = :id")
        TransportLoad lockById(@Param("id") Long id);

        /** work: LATE = on the road after the day agreed with the carrier; PROBLEMS = open delivery problems; INVOICE = an invoice waits for a decision. */
        @Query("select e from TransportLoad e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:carrier is null or e.carrierRef = :carrier)"
                + " and (:q is null or lower(e.loadNumber) like :q or lower(e.carrierReference) like :q or exists (select s.id from TransportShipment s where s.loadId = e.id"
                + " and (lower(s.shipmentNumber) like :q or lower(s.orderNumber) like :q)))"
                + " and (:work is null"
                + " or :work = 'LATE' and e.status = com.rollingstone.scm.shipping.transport.TransportLoad.Status.IN_TRANSIT and (e.expectedDelivery > e.plannedDelivery or e.plannedDelivery < :today)"
                + " or :work = 'PROBLEMS' and exists (select d.id from TransportDiscrepancy d where d.loadId = e.id and d.status = com.rollingstone.scm.shipping.transport.TransportDiscrepancy.Status.OPEN)"
                + " or :work = 'INVOICE' and exists (select i.id from FreightInvoice i where i.loadId = e.id and i.status = com.rollingstone.scm.shipping.transport.FreightInvoice.Status.TO_DECIDE))")
        Page<TransportLoad> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("carrier") String carrier, @Param("q") String q,
                                   @Param("work") String work, @Param("today") LocalDate today, Pageable pageable);"""),
    'LoadStop': ('load_stop', 'One delivery address of a load, in driving order. CANCELLED when its last shipment was taken off the load.', [
        ('loadId', 'id', 'r'), ('stopNumber', 'int', 'r'), ('addressSnapshot', 'json', 'r'), ('deliveredOn', 'day', 'n'), ('status', 'enum:PLANNED,DELIVERED,CANCELLED', '')], """
        List<LoadStop> findByTenantIdAndLoadIdOrderByStopNumber(String tenantId, Long loadId);"""),
    'TransportShipment': ('transport_shipment', 'A shipment on a load. A shipment is on one load at a time (the database enforces it); REMOVED when it was taken off or the load was cancelled.', [
        ('loadId', 'id', 'r'), ('stopId', 'id', 'r'), ('shipmentId', 'id', 'r', 'shipment_ref'), ('shipmentNumber', 'str:64', 'r'), ('orderNumber', 'str:64', 'r'),
        ('packageCount', 'int', 'r'), ('sourceDomain', 'str:64', 'r'), ('weightKg', 'qty', 'r'), ('status', 'enum:ON_LOAD,IN_TRANSIT,DELIVERED,REMOVED', '')], """
        List<TransportShipment> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);

        Optional<TransportShipment> findFirstByTenantIdAndShipmentIdAndStatusNot(String tenantId, Long shipmentId, Status status);"""),
    'LoadPackage': ('load_package', 'A package somebody scanned onto the truck.', [
        ('loadId', 'id', 'r'), ('transportShipmentId', 'id', 'r'), ('packageRef', 'id', 'r'), ('packageCode', 'str:100', 'r'), ('loadedAt', 'at', 'r')], """
        List<LoadPackage> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);"""),
    'Tender': ('tender', 'A load offered to one carrier service at the price of its contract, and what the carrier answered. One open tender per load.', [
        ('loadId', 'id', 'r'), ('carrierRef', 'str:64', 'r'), ('carrierServiceRef', 'str:64', 'r'), ('mode', 'str:64', 'r'), ('tenderNumber', 'int', 'r'), ('tenderUuid', 'uuid', 'r'),
        ('offeredCost', 'qty', 'r'), ('currency', 'cur', 'r'), ('quote', 'json', 'r'), ('plannedDelivery', 'day', 'r'), ('responseDue', 'at', 'r'),
        ('status', 'enum:OFFERED,ACCEPTED,DECLINED,WITHDRAWN', ''), ('answeredAt', 'at', 'n'), ('answeredBy', 'str:255', 'n'), ('carrierReference', 'str:100', 'n'), ('reason', 'str:1000', 'n')], """
        List<Tender> findByTenantIdAndLoadIdOrderByTenderNumber(String tenantId, Long loadId);"""),
    'TrackingEvent': ('tracking_event', 'What the carrier told us on the way: PROGRESS, or DELAYED with the new day of delivery. Append-only.', [
        ('loadId', 'id', 'r'), ('sourceSystem', 'str:64', 'r'), ('externalEventId', 'str:100', 'r'), ('eventType', 'str:64', 'r'), ('occurredAt', 'at', 'r'), ('receivedAt', 'at', 'r'),
        ('place', 'str:200', 'rn'), ('expectedDelivery', 'day', 'rn'), ('comment', 'str:1000', 'rn')], """
        List<TrackingEvent> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);"""),
    'ProofOfDelivery': ('proof_of_delivery', 'Who signed for the goods of a stop, and when. Append-only.', [
        ('stopId', 'id', 'r'), ('podUuid', 'uuid', 'r'), ('receivedOn', 'day', 'r'), ('receivedBy', 'str:200', 'r'), ('comment', 'str:1000', 'rn'), ('status', 'str:64', 'r')], """
        List<ProofOfDelivery> findByTenantIdAndStopIdInOrderById(String tenantId, Collection<Long> stopIds);"""),
    'PodShipment': ('pod_shipment', 'What the receiver counted of one shipment: packages received (damaged ones included), refused and missing. Append-only.', [
        ('podId', 'id', 'r'), ('transportShipmentId', 'id', 'r'), ('receivedPackages', 'int', 'r'), ('damagedPackages', 'int', 'r'), ('refusedPackages', 'int', 'r'), ('missingPackages', 'int', 'r')], """
        List<PodShipment> findByTenantIdAndTransportShipmentIdInOrderById(String tenantId, Collection<Long> transportShipmentIds);"""),
    'TransportDiscrepancy': ('transport_discrepancy', 'Packages that were not delivered as they left. OPEN until somebody says how it was settled.', [
        ('loadId', 'id', 'r'), ('transportShipmentId', 'id', 'r'), ('podId', 'id', 'r'), ('discrepancyType', 'enum:DAMAGED,REFUSED,MISSING', 'r'), ('packages', 'int', 'r'),
        ('status', 'enum:OPEN,RESOLVED', ''), ('resolution', 'str:1000', 'n'), ('resolvedAt', 'at', 'n')], """
        List<TransportDiscrepancy> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        boolean existsByTenantIdAndLoadIdAndStatus(String tenantId, Long loadId, Status status);"""),
    'FreightInvoice': ('freight_invoice', "The carrier's invoice for a load, compared with the agreed price. APPROVED by the comparison itself or by a person; DISPUTED: the carrier\n * must send a corrected one.", [
        ('loadId', 'id', 'r'), ('carrierRef', 'str:64', 'r'), ('invoiceNumber', 'str:64', 'r'), ('amount', 'qty', 'r'), ('currency', 'cur', 'r'), ('agreedAmount', 'qty', 'r'),
        ('reason', 'str:1000', 'r'), ('status', 'enum:TO_DECIDE,APPROVED,DISPUTED', ''), ('decidedBy', 'str:255', 'n'), ('decidedAt', 'at', 'n'), ('comment', 'str:1000', 'n')], """
        List<FreightInvoice> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);

        boolean existsByTenantIdAndCarrierRefAndInvoiceNumber(String tenantId, String carrierRef, String invoiceNumber);

        long countByTenantIdAndStatus(String tenantId, Status status);"""),
    'LoadStatusHistory': ('load_status_history', 'Every status a load had. Append-only.', [
        ('loadId', 'id', 'r'), ('eventUuid', 'uuid', 'r'), ('previousStatus', 'str:64', 'rn'), ('nextStatus', 'str:64', 'r'), ('occurredAt', 'at', 'r'), ('reason', 'str:64', 'rn'), ('comment', 'str:1000', 'rn')], """
        List<LoadStatusHistory> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);"""),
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
    java = f"""package com.rollingstone.scm.shipping.transport;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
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

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * {doc}
 */
@Entity
@Table(name = "{tab}", catalog = "scm_transportation_execution_db")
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
