#!/usr/bin/env python3
"""Generates the JPA entities of shipping-service (package shipment, scm_shipping_db): shipments, the outbound orders and
lines they carry, ship-to address, packages and their lines, carrier bookings and labels, manifests, ship
confirmations, status history and shipping exceptions. Reuses the column/entity helpers of
tools/codegen/gen-purchase-order-entities.py. arg: service dir.

    python3 tools/codegen/gen-shipping-entities.py platform-services/shipping-service
"""
import os, sys
HERE = os.path.dirname(os.path.abspath(__file__))
src = open(os.environ.get("PO_GEN", os.path.join(HERE, "gen-purchase-order-entities.py"))).read()
src = src[:src.index('\nQ = "    "')]
src = src.replace('BASE = sys.argv[1] + "/src/main/java/com/rollingstone/scm/purchaseorder"', 'BASE = sys.argv[1] + "/src/main/java/com/rollingstone/scm/shipping"')
src = src.replace('PKG = "com.rollingstone.scm.purchaseorder"', 'PKG = "com.rollingstone.scm.shipping"')
exec(src)


def search(name, extra_where, params):
    return ("        @Query(\"select e from %s e where e.tenantId = :tenantId%s\")\n        Page<%s> search(@Param(\"tenantId\") String tenantId, %s, Pageable pageable);\n"
            % (name, extra_where, name, params))


def lock(name):
    return ("        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)\n"
            "        @Query(\"select e from %s e where e.id = :id\")\n        %s lockById(@Param(\"id\") Long id);\n" % (name, name))


SHIPMENT_STATUS = ["OPEN", "BOOKED", "MANIFESTED", "SHIPPED"]
PACKAGE_STATUS = ["OPEN", "WEIGHED", "LABELED", "MANIFESTED", "SHIPPED"]

gen("shipment", "Shipment", "shipment", """ * What leaves one facility for one staged outbound order of warehouse-outbound-service: its packages (one per tote),
 * the parcel carrier service that carries them, the booking and labels, the manifest. Facility, owner (legal entity),
 * customer (destination_ref), carrier and carrier service by code. OPEN (packages to weigh, carrier to choose) ->
 * BOOKED (carrier simulator booked it, every package labelled) -> MANIFESTED (on the carrier's open manifest) ->
 * SHIPPED (the manifest was closed). Voiding a booking takes a BOOKED shipment back to OPEN.""",
    [("facility_ref", "str:64", "nf"), ("shipment_number", "str:100", "nf"), ("owner_ref", "str:64", "nf"), ("service_level", "str:64", ""),
     ("carrier_ref", "str:64", ""), ("carrier_service_ref", "str:64", ""), ("mode", "str:64", "n"), ("destination_type", "str:64", "n"),
     ("destination_ref", "str:64", ""), ("status", "enum:Status", "n"), ("ship_by", "instant", ""), ("shipped_at", "instant", ""),
     ("comment", "str:1000", "")],
    ["facility_ref", "shipment_number", "owner_ref"], enums={"Status": SHIPMENT_STATUS},
    repo="""        Optional<Shipment> findByTenantIdAndShipmentNumber(String tenantId, String shipmentNumber);

        Optional<Shipment> findByTenantIdAndId(String tenantId, Long id);

        long countByTenantId(String tenantId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndStatusAndMode(String tenantId, Status status, String mode);

""" + lock("Shipment") + search("Shipment", " and (:status is null or e.status = :status) and (:mode is null or e.mode = :mode) and (:facility is null or e.facilityRef = :facility)"
        " and (:carrier is null or e.carrierRef = :carrier)"
        " and (:q is null or lower(e.shipmentNumber) like :q or lower(e.destinationRef) like :q)",
        '@Param("status") Status status, @Param("mode") String mode, @Param("facility") String facility, @Param("carrier") String carrier, @Param("q") String q'))

gen("shipment", "ShipmentOrder", "shipment_order", """ * The outbound order a shipment carries (one per shipment in the POC): its id and number in warehouse-outbound-service
 * and the order / fulfillment numbers of order-management-service.""",
    [("shipment_id", "long", "nf"), ("outbound_order_ref", "long", "nf"), ("outbound_number", "str:64", "nf"), ("order_number", "str:64", "nf"),
     ("fulfillment_number", "str:64", "nf")],
    ["shipment_id", "outbound_order_ref", "outbound_number", "order_number", "fulfillment_number"],
    repo="""        List<ShipmentOrder> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);

        Optional<ShipmentOrder> findByTenantIdAndOutboundOrderRef(String tenantId, Long outboundOrderRef);

        Optional<ShipmentOrder> findFirstByTenantIdAndOutboundNumber(String tenantId, String outboundNumber);
""")

gen("shipment", "ShipmentLine", "shipment_line", """ * One outbound line in a shipment: the item and how much of it was picked into the totes (planned) and left (shipped),
 * in the item's base unit (uom).""",
    [("order_id", "long", "nf"), ("outbound_line_ref", "long", "nf"), ("order_line_number", "int", "nf"), ("item_ref", "str:64", "nf"),
     ("planned_qty", "dec", "nf"), ("shipped_qty", "dec", "n"), ("uom", "str:64", "nf")],
    ["order_id", "outbound_line_ref", "order_line_number", "item_ref", "planned_qty", "uom"],
    repo="""        List<ShipmentLine> findByTenantIdAndOrderIdInOrderById(String tenantId, java.util.Collection<Long> orderIds);
""")

gen("shipment", "ShipmentAddress", "shipment_address", " * Where a shipment goes (SHIP_TO), as warehouse-outbound sent it: a JSON snapshot (name, line1, city, postalCode ...).",
    [("shipment_id", "long", "nf"), ("address_type", "str:64", "nf"), ("address_snapshot", "json", "n")],
    ["shipment_id", "address_type"],
    repo="""        List<ShipmentAddress> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);
""")

gen("shipment", "ShipmentPackage", "shipment_package", """ * One package of a shipment: a tote warehouse-outbound handed off (package_ref = its container id, package_code = its
 * barcode). The weight is entered at the pack bench. OPEN -> WEIGHED -> LABELED (booked) -> MANIFESTED -> SHIPPED.""",
    [("shipment_id", "long", "nf"), ("package_ref", "long", "nf"), ("handling_unit_ref", "long", "f"), ("package_code", "str:100", "nf"),
     ("weight", "dec", ""), ("weight_uom", "str:64", ""), ("status", "enum:Status", "n")],
    ["shipment_id", "package_ref", "handling_unit_ref", "package_code"], enums={"Status": PACKAGE_STATUS},
    repo="""        List<ShipmentPackage> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);

        Optional<ShipmentPackage> findByTenantIdAndShipmentIdAndPackageCode(String tenantId, Long shipmentId, String packageCode);

        Optional<ShipmentPackage> findByTenantIdAndId(String tenantId, Long id);

""" + lock("ShipmentPackage"))

gen("shipment", "ShipmentPackageLine", "shipment_package_line", " * How much of a shipment line is in a package (base unit).",
    [("package_id", "long", "nf"), ("line_id", "long", "nf"), ("qty", "dec", "nf")],
    ["package_id", "line_id", "qty"],
    repo="""        List<ShipmentPackageLine> findByTenantIdAndPackageIdInOrderById(String tenantId, java.util.Collection<Long> packageIds);
""")

gen("shipment", "CarrierBooking", "carrier_booking", """ * One booking attempt of a shipment with a carrier service (by the built-in carrier simulator until carrier
 * integrations exist): BOOKED with a booking reference, REFUSED with a reason (the carrier is not active, the service is
 * not offered, a package is over the service's weight limit), or VOIDED by a supervisor. request_uuid counts it once.""",
    [("shipment_id", "long", "nf"), ("request_uuid", "bin:16", "nf"), ("booking_reference", "str:255", ""), ("carrier_ref", "str:64", "nf"),
     ("carrier_service_ref", "str:64", "nf"), ("reason_code", "str:64", ""), ("detail", "str:1000", ""), ("booked_at", "instant", ""),
     ("status", "enum:Status", "n")],
    ["shipment_id", "request_uuid", "carrier_ref", "carrier_service_ref"], enums={"Status": ["BOOKED", "REFUSED", "VOIDED"]},
    repo="""        List<CarrierBooking> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);

        Optional<CarrierBooking> findFirstByTenantIdAndShipmentIdAndStatusOrderByIdDesc(String tenantId, Long shipmentId, Status status);
""")

gen("shipment", "CarrierLabel", "carrier_label", """ * The label of a package for one booking (label_version counts relabels). The simulator's label is a short text with
 * the tracking number; object_key stays empty until labels are stored as documents. ACTIVE, or VOID once its booking
 * is voided.""",
    [("package_id", "long", "nf"), ("request_uuid", "bin:16", "nf"), ("label_version", "int", "nf"), ("tracking_number", "str:255", ""),
     ("object_key", "str:255", ""), ("label_text", "str:2000", ""), ("status", "enum:Status", "n")],
    ["package_id", "request_uuid", "label_version"], enums={"Status": ["ACTIVE", "VOID"]},
    repo="""        List<CarrierLabel> findByTenantIdAndPackageIdInOrderById(String tenantId, java.util.Collection<Long> packageIds);

        Optional<CarrierLabel> findFirstByTenantIdAndPackageIdOrderByLabelVersionDesc(String tenantId, Long packageId);
""")

gen("shipment", "CarrierManifest", "carrier_manifest", """ * What one carrier collects at one facility: the packages of every shipment put on it. At most one OPEN manifest per
 * facility and carrier (the database's open_manifest_key); closing it ships every shipment on it.""",
    [("facility_ref", "str:64", "nf"), ("carrier_ref", "str:64", "nf"), ("manifest_number", "str:100", "nf"), ("status", "enum:Status", "n"),
     ("closed_at", "instant", "")],
    ["facility_ref", "carrier_ref", "manifest_number"], enums={"Status": ["OPEN", "CLOSED"]},
    repo="""        Optional<CarrierManifest> findByTenantIdAndManifestNumber(String tenantId, String manifestNumber);

        Optional<CarrierManifest> findFirstByTenantIdAndFacilityRefAndCarrierRefAndStatus(String tenantId, String facilityRef, String carrierRef,
                                                                                          Status status);

        Optional<CarrierManifest> findByTenantIdAndId(String tenantId, Long id);

        long countByTenantIdAndStatus(String tenantId, Status status);

""" + lock("CarrierManifest") + search("CarrierManifest", " and (:status is null or e.status = :status) and (:carrier is null or e.carrierRef = :carrier)"
        " and (:q is null or lower(e.manifestNumber) like :q or lower(e.facilityRef) like :q)",
        '@Param("status") Status status, @Param("carrier") String carrier, @Param("q") String q'))

gen("shipment", "ManifestPackage", "manifest_package", " * A package on a manifest (a package is on one manifest only).",
    [("manifest_id", "long", "nf"), ("package_id", "long", "nf")],
    ["manifest_id", "package_id"],
    repo="""        List<ManifestPackage> findByTenantIdAndManifestIdOrderById(String tenantId, Long manifestId);

        Optional<ManifestPackage> findByTenantIdAndPackageId(String tenantId, Long packageId);

        long countByTenantIdAndManifestId(String tenantId, Long manifestId);
""")

gen("shipment", "ShipConfirmation", "ship_confirmation", """ * The shipment left the building (written once, when its manifest was closed; append-only). confirmation_uuid is the
 * id warehouse-outbound counts the shipment by.""",
    [("shipment_id", "long", "nf"), ("confirmation_uuid", "bin:16", "nf"), ("status", "str:64", "nf"), ("requested_at", "instant", "nf"),
     ("committed_at", "instant", "f")],
    ["shipment_id", "confirmation_uuid", "status", "requested_at", "committed_at"],
    repo="""        Optional<ShipConfirmation> findByTenantIdAndShipmentId(String tenantId, Long shipmentId);
""")

gen("shipment", "ShipmentStatusHistory", "shipment_status_history", " * Every status change of a shipment and who made it (append-only).",
    [("shipment_id", "long", "nf"), ("from_status", "str:64", "f"), ("to_status", "str:64", "nf"), ("occurred_at", "instant", "nf"),
     ("actor_subject", "str:255", "nf"), ("reason_code", "str:64", "f"), ("comment", "str:1000", "f")],
    ["shipment_id", "from_status", "to_status", "occurred_at", "actor_subject", "reason_code", "comment"],
    repo="""        List<ShipmentStatusHistory> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);
""")

gen("shipment", "ShippingException", "shipping_exception", """ * Something on a shipment a supervisor must look at (the carrier refused a booking ...). OPEN until RESOLVED.""",
    [("shipment_id", "long", "nf"), ("package_id", "long", "f"), ("reason_code", "str:64", "nf"), ("detail", "str:1000", "nf"),
     ("status", "enum:Status", "n"), ("resolved_at", "instant", "")],
    ["shipment_id", "package_id", "reason_code", "detail"], enums={"Status": ["OPEN", "RESOLVED"]},
    repo="""        List<ShippingException> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);

        List<ShippingException> findByTenantIdAndShipmentIdAndStatus(String tenantId, Long shipmentId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);

        Page<ShippingException> findByTenantIdAndStatus(String tenantId, Status status, Pageable pageable);
""")

print("entities written")
