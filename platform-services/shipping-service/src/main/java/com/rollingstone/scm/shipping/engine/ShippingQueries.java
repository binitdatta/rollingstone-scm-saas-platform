package com.rollingstone.scm.shipping.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.shipping.common.error.ApiException;
import com.rollingstone.scm.shipping.common.json.JsonSupport;
import com.rollingstone.scm.shipping.common.web.PageResponse;
import com.rollingstone.scm.shipping.common.web.Paging;
import com.rollingstone.scm.shipping.remote.RemoteServices;
import com.rollingstone.scm.shipping.remote.RemoteServices.CarrierInfo;
import com.rollingstone.scm.shipping.shipment.CarrierBooking;
import com.rollingstone.scm.shipping.shipment.CarrierLabel;
import com.rollingstone.scm.shipping.shipment.CarrierManifest;
import com.rollingstone.scm.shipping.shipment.ManifestPackage;
import com.rollingstone.scm.shipping.shipment.ShipConfirmation;
import com.rollingstone.scm.shipping.shipment.Shipment;
import com.rollingstone.scm.shipping.shipment.ShipmentAddress;
import com.rollingstone.scm.shipping.shipment.ShipmentLine;
import com.rollingstone.scm.shipping.shipment.ShipmentOrder;
import com.rollingstone.scm.shipping.shipment.ShipmentPackage;
import com.rollingstone.scm.shipping.shipment.ShipmentPackageLine;
import com.rollingstone.scm.shipping.shipment.ShipmentStatusHistory;
import com.rollingstone.scm.shipping.shipment.ShippingException;
import com.rollingstone.scm.shipping.tenant.TenantContext;
import com.rollingstone.scm.shipping.transport.LoadQueries;

/** Every read of the shipping API and UI: shipments, manifests, open shipping exceptions, a carrier's parcel services, the dashboard. */
@Service
@Transactional(readOnly = true)
public class ShippingQueries {

    private static final Sort NEWEST = Sort.by(Sort.Direction.DESC, "id");

    private final TenantContext tenants;
    private final RemoteServices remote;
    private final Shipment.Repository shipments;
    private final ShipmentOrder.Repository orders;
    private final ShipmentLine.Repository lines;
    private final ShipmentAddress.Repository addresses;
    private final ShipmentPackage.Repository packages;
    private final ShipmentPackageLine.Repository packageLines;
    private final CarrierBooking.Repository bookings;
    private final CarrierLabel.Repository labels;
    private final CarrierManifest.Repository manifests;
    private final ManifestPackage.Repository manifestPackages;
    private final ShipConfirmation.Repository confirmations;
    private final ShipmentStatusHistory.Repository history;
    private final ShippingException.Repository exceptions;
    private final JsonSupport json;
    private final LoadQueries loads;

    public ShippingQueries(TenantContext tenants, RemoteServices remote, Shipment.Repository shipments, ShipmentOrder.Repository orders,
                           ShipmentLine.Repository lines, ShipmentAddress.Repository addresses, ShipmentPackage.Repository packages,
                           ShipmentPackageLine.Repository packageLines, CarrierBooking.Repository bookings, CarrierLabel.Repository labels,
                           CarrierManifest.Repository manifests, ManifestPackage.Repository manifestPackages, ShipConfirmation.Repository confirmations,
                           ShipmentStatusHistory.Repository history, ShippingException.Repository exceptions, JsonSupport json,
                           LoadQueries loads) {
        this.loads = loads;
        this.tenants = tenants;
        this.remote = remote;
        this.shipments = shipments;
        this.orders = orders;
        this.lines = lines;
        this.addresses = addresses;
        this.packages = packages;
        this.packageLines = packageLines;
        this.bookings = bookings;
        this.labels = labels;
        this.manifests = manifests;
        this.manifestPackages = manifestPackages;
        this.confirmations = confirmations;
        this.history = history;
        this.exceptions = exceptions;
        this.json = json;
    }

    // ------------------------------------------------------------------ shipments

    public PageResponse<Map<String, Object>> shipments(String tenant, String status, String mode, String facility, String carrier, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(shipments.search(t, parse(Shipment.Status.class, status, "status"), upper(mode), upper(facility), upper(carrier), like(q),
                Paging.of(page, size, NEWEST)), this::summary);
    }

    public Map<String, Object> shipment(String tenant, String number) {
        String t = tenants.read(tenant).tenantId();
        return detail(shipments.findByTenantIdAndShipmentNumber(t, upper(number) == null ? "" : upper(number))
                .orElseThrow(() -> new ApiException.NotFound("Shipment", number)));
    }

    /** The shipment of an outbound order of warehouse-outbound-service, by its outbound number (404 while there is none yet). */
    public Map<String, Object> shipmentOfOutbound(String tenant, String outboundNumber) {
        String t = tenants.read(tenant).tenantId();
        ShipmentOrder so = orders.findFirstByTenantIdAndOutboundNumber(t, upper(outboundNumber) == null ? "" : upper(outboundNumber))
                .orElseThrow(() -> new ApiException.NotFound("Shipment of outbound order", outboundNumber));
        return detail(shipments.findById(so.getShipmentId()).orElseThrow());
    }

    public Map<String, Object> shipmentById(long id) {
        return detail(shipments.findById(id).orElseThrow());
    }

    Map<String, Object> summary(Shipment s) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", s.getId());
        v.put("shipmentNumber", s.getShipmentNumber());
        v.put("status", s.getStatus().name());
        v.put("facilityCode", s.getFacilityRef());
        v.put("ownerCode", s.getOwnerRef());
        v.put("customerCode", s.getDestinationRef());
        v.put("mode", s.getMode());
        v.put("serviceLevel", s.getServiceLevel());
        v.put("carrierCode", s.getCarrierRef());
        v.put("serviceCode", s.getCarrierServiceRef());
        v.put("shipBy", s.getShipBy());
        v.put("shippedAt", s.getShippedAt());
        orders.findByTenantIdAndShipmentIdOrderById(s.getTenantId(), s.getId()).stream().findFirst().ifPresent(o -> {
            v.put("outboundId", o.getOutboundOrderRef());
            v.put("outboundNumber", o.getOutboundNumber());
            v.put("orderNumber", o.getOrderNumber());
            v.put("fulfillmentNumber", o.getFulfillmentNumber());
        });
        v.put("createdAt", s.getCreatedAt());
        v.put("updatedAt", s.getUpdatedAt());
        v.put("version", s.version());
        return v;
    }

    Map<String, Object> detail(Shipment s) {
        String t = s.getTenantId();
        Map<String, Object> v = summary(s);
        v.put("comment", s.getComment());
        Map<String, Object> load = loads.loadOf(t, s.getId());
        v.put("loadNumber", load == null ? null : load.get("loadNumber"));
        for (ShipmentAddress a : addresses.findByTenantIdAndShipmentIdOrderById(t, s.getId())) {
            if ("SHIP_TO".equals(a.getAddressType()) && a.getAddressSnapshot() != null) {
                v.put("shipTo", json.mapper().convertValue(json.read(a.getAddressSnapshot()), Map.class));
            }
        }
        List<ShipmentOrder> os = orders.findByTenantIdAndShipmentIdOrderById(t, s.getId());
        List<ShipmentLine> ls = lines.findByTenantIdAndOrderIdInOrderById(t, os.stream().map(ShipmentOrder::getId).toList());
        Map<Long, ShipmentLine> lineById = new HashMap<>();
        List<Map<String, Object>> lv = new ArrayList<>();
        for (ShipmentLine l : ls) {
            lineById.put(l.getId(), l);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", l.getId());
            m.put("outboundLineId", l.getOutboundLineRef());
            m.put("lineNumber", l.getOrderLineNumber());
            m.put("itemCode", l.getItemRef());
            m.put("planned", ShippingJournal.norm(l.getPlannedQty()));
            m.put("shipped", ShippingJournal.norm(l.getShippedQty()));
            m.put("uom", l.getUom());
            lv.add(m);
        }
        v.put("lines", lv);
        List<ShipmentPackage> ps = packages.findByTenantIdAndShipmentIdOrderById(t, s.getId());
        List<Long> packageIds = ps.stream().map(ShipmentPackage::getId).toList();
        Map<Long, List<ShipmentPackageLine>> contents = packageLines.findByTenantIdAndPackageIdInOrderById(t, packageIds).stream()
                .collect(Collectors.groupingBy(ShipmentPackageLine::getPackageId));
        Map<Long, List<CarrierLabel>> labelsOf = labels.findByTenantIdAndPackageIdInOrderById(t, packageIds).stream()
                .collect(Collectors.groupingBy(CarrierLabel::getPackageId));
        List<Map<String, Object>> pv = new ArrayList<>();
        String manifestNumber = null;
        for (ShipmentPackage p : ps) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("packageCode", p.getPackageCode());
            m.put("status", p.getStatus().name());
            m.put("weight", ShippingJournal.norm(p.getWeight()));
            m.put("weightUom", p.getWeightUom());
            m.put("weightKg", p.getWeight() == null ? null : ShippingJournal.norm(CarrierSimulator.toKg(p.getWeight(), p.getWeightUom())
                    .setScale(3, java.math.RoundingMode.HALF_UP)));
            m.put("contents", contents.getOrDefault(p.getId(), List.of()).stream().map(c -> {
                Map<String, Object> x = new LinkedHashMap<>();
                ShipmentLine l = lineById.get(c.getLineId());
                x.put("lineNumber", l == null ? null : l.getOrderLineNumber());
                x.put("itemCode", l == null ? null : l.getItemRef());
                x.put("quantity", ShippingJournal.norm(c.getQty()));
                x.put("uom", l == null ? null : l.getUom());
                return x;
            }).toList());
            List<CarrierLabel> pl = labelsOf.getOrDefault(p.getId(), List.of());
            m.put("trackingNumber", pl.stream().filter(l -> l.getStatus() == CarrierLabel.Status.ACTIVE).map(CarrierLabel::getTrackingNumber)
                    .reduce((a, b) -> b).orElse(null));
            m.put("labels", pl.stream().map(l -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("version", l.getLabelVersion());
                x.put("status", l.getStatus().name());
                x.put("trackingNumber", l.getTrackingNumber());
                x.put("text", l.getLabelText());
                x.put("createdAt", l.getCreatedAt());
                return x;
            }).toList());
            String mf = manifestPackages.findByTenantIdAndPackageId(t, p.getId())
                    .flatMap(mp -> manifests.findById(mp.getManifestId())).map(CarrierManifest::getManifestNumber).orElse(null);
            m.put("manifestNumber", mf);
            if (mf != null) {
                manifestNumber = mf;
            }
            pv.add(m);
        }
        v.put("packages", pv);
        v.put("manifestNumber", manifestNumber);
        v.put("bookings", bookings.findByTenantIdAndShipmentIdOrderById(t, s.getId()).stream().map(b -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", b.getId());
            m.put("status", b.getStatus().name());
            m.put("carrierCode", b.getCarrierRef());
            m.put("serviceCode", b.getCarrierServiceRef());
            m.put("bookingReference", b.getBookingReference());
            m.put("reasonCode", b.getReasonCode());
            m.put("detail", b.getDetail());
            m.put("bookedAt", b.getBookedAt());
            m.put("createdAt", b.getCreatedAt());
            m.put("by", b.getCreatedBy());
            return m;
        }).toList());
        v.put("bookingReference", bookings.findFirstByTenantIdAndShipmentIdAndStatusOrderByIdDesc(t, s.getId(), CarrierBooking.Status.BOOKED)
                .map(CarrierBooking::getBookingReference).orElse(null));
        if (load != null) {
            v.put("bookingReference", load.get("carrierReference")); // the trucker's reference, not one of ours
        }
        confirmations.findByTenantIdAndShipmentId(t, s.getId()).ifPresent(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("confirmationId", ShippingJournal.uuid(c.getConfirmationUuid()).toString());
            m.put("status", c.getStatus());
            m.put("committedAt", c.getCommittedAt());
            m.put("by", c.getCreatedBy());
            v.put("shipConfirmation", m);
        });
        v.put("exceptions", exceptions.findByTenantIdAndShipmentIdOrderById(t, s.getId()).stream().map(this::exception).toList());
        v.put("history", history.findByTenantIdAndShipmentIdOrderById(t, s.getId()).stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", h.getFromStatus());
            m.put("to", h.getToStatus());
            m.put("at", h.getOccurredAt());
            m.put("by", h.getActorSubject());
            m.put("reason", h.getReasonCode());
            m.put("comment", h.getComment());
            return m;
        }).toList());
        return v;
    }

    private Map<String, Object> exception(ShippingException x) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", x.getId());
        m.put("status", x.getStatus().name());
        m.put("reasonCode", x.getReasonCode());
        m.put("detail", x.getDetail());
        m.put("createdAt", x.getCreatedAt());
        m.put("resolvedAt", x.getResolvedAt());
        m.put("by", x.getUpdatedBy());
        return m;
    }

    // ------------------------------------------------------------------ manifests

    public PageResponse<Map<String, Object>> manifests(String tenant, String status, String carrier, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(manifests.search(t, parse(CarrierManifest.Status.class, status, "status"), upper(carrier), like(q),
                Paging.of(page, size, NEWEST)), this::manifestSummary);
    }

    public Map<String, Object> manifest(String tenant, String number) {
        String t = tenants.read(tenant).tenantId();
        return manifestDetail(manifests.findByTenantIdAndManifestNumber(t, upper(number) == null ? "" : upper(number))
                .orElseThrow(() -> new ApiException.NotFound("Manifest", number)));
    }

    public Map<String, Object> manifestById(long id) {
        return manifestDetail(manifests.findById(id).orElseThrow());
    }

    Map<String, Object> manifestSummary(CarrierManifest m) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", m.getId());
        v.put("manifestNumber", m.getManifestNumber());
        v.put("status", m.getStatus().name());
        v.put("facilityCode", m.getFacilityRef());
        v.put("carrierCode", m.getCarrierRef());
        v.put("packageCount", manifestPackages.countByTenantIdAndManifestId(m.getTenantId(), m.getId()));
        v.put("createdAt", m.getCreatedAt());
        v.put("closedAt", m.getClosedAt());
        v.put("closedBy", m.getStatus() == CarrierManifest.Status.CLOSED ? m.getUpdatedBy() : null);
        v.put("version", m.version());
        return v;
    }

    Map<String, Object> manifestDetail(CarrierManifest m) {
        String t = m.getTenantId();
        Map<String, Object> v = manifestSummary(m);
        Map<Long, Map<String, Object>> byShipment = new LinkedHashMap<>();
        BigDecimal kg = BigDecimal.ZERO;
        for (ManifestPackage mp : manifestPackages.findByTenantIdAndManifestIdOrderById(t, m.getId())) {
            ShipmentPackage p = packages.findById(mp.getPackageId()).orElse(null);
            if (p == null) {
                continue;
            }
            if (p.getWeight() != null) {
                kg = kg.add(CarrierSimulator.toKg(p.getWeight(), p.getWeightUom()));
            }
            Map<String, Object> sv = byShipment.computeIfAbsent(p.getShipmentId(), id -> {
                Shipment s = shipments.findById(id).orElseThrow();
                Map<String, Object> x = summary(s);
                x.put("packages", new ArrayList<Map<String, Object>>());
                return x;
            });
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("packageCode", p.getPackageCode());
            pm.put("status", p.getStatus().name());
            pm.put("weight", ShippingJournal.norm(p.getWeight()));
            pm.put("weightUom", p.getWeightUom());
            pm.put("trackingNumber", labels.findByTenantIdAndPackageIdInOrderById(t, List.of(p.getId())).stream()
                    .filter(l -> l.getStatus() == CarrierLabel.Status.ACTIVE).map(CarrierLabel::getTrackingNumber).reduce((a, b) -> b).orElse(null));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> list = (List<Map<String, Object>>) sv.get("packages");
            list.add(pm);
        }
        v.put("shipments", new ArrayList<>(byShipment.values()));
        v.put("shipmentCount", byShipment.size());
        v.put("totalWeightKg", ShippingJournal.norm(kg.setScale(3, java.math.RoundingMode.HALF_UP)));
        return v;
    }

    // ------------------------------------------------------------------ exceptions, carriers, dashboard

    public PageResponse<Map<String, Object>> openExceptions(String tenant, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(exceptions.findByTenantIdAndStatus(t, ShippingException.Status.OPEN, Paging.of(page, size, NEWEST)), x -> {
            Map<String, Object> m = exception(x);
            shipments.findById(x.getShipmentId()).ifPresent(s -> {
                m.put("shipmentNumber", s.getShipmentNumber());
                m.put("shipmentStatus", s.getStatus().name());
                m.put("carrierCode", s.getCarrierRef());
                m.put("serviceCode", s.getCarrierServiceRef());
            });
            return m;
        });
    }

    /**
     * A carrier's services as carrier-master-service describes them, for the carrier picker: code, name, mode, status,
     * weight limit and whether shipping can book it (ACTIVE PARCEL service of an ACTIVE carrier).
     */
    public Map<String, Object> carrierServices(String tenant, String carrierCode) {
        String t = tenants.read(tenant).tenantId();
        String code = upper(carrierCode);
        CarrierInfo c = remote.carrier(t, code, "-");
        if (c == null) {
            throw new ApiException.NotFound("Carrier", code);
        }
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("carrierCode", code);
        v.put("status", c.status());
        v.put("services", c.services().values().stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("serviceCode", s.code());
            m.put("name", s.name());
            m.put("mode", s.mode());
            m.put("status", s.status());
            m.put("maxWeightKg", ShippingJournal.norm(s.maxWeightKg()));
            m.put("transitDays", s.minTransitDays() + "-" + s.maxTransitDays());
            m.put("bookable", CarrierSimulator.serviceProblem(c, code, s.code()) == null);
            return m;
        }).toList());
        return v;
    }

    public Map<String, Object> dashboard(String tenant) {
        String t = tenants.read(tenant).tenantId();
        Map<String, Object> v = new LinkedHashMap<>();
        Map<String, Object> s = new LinkedHashMap<>();
        for (Shipment.Status st : Shipment.Status.values()) {
            s.put(st.name(), shipments.countByTenantIdAndStatus(t, st));
        }
        v.put("shipments", s);
        // parcels only: a shipment on a truck load is worked on its load
        v.put("parcelsToBook", shipments.countByTenantIdAndStatusAndMode(t, Shipment.Status.OPEN, "PARCEL"));
        v.put("parcelsToManifest", shipments.countByTenantIdAndStatusAndMode(t, Shipment.Status.BOOKED, "PARCEL"));
        v.put("transport", loads.dashboard(tenant));
        v.put("openManifests", manifests.countByTenantIdAndStatus(t, CarrierManifest.Status.OPEN));
        v.put("closedManifests", manifests.countByTenantIdAndStatus(t, CarrierManifest.Status.CLOSED));
        v.put("openExceptions", exceptions.countByTenantIdAndStatus(t, ShippingException.Status.OPEN));
        return v;
    }

    // ------------------------------------------------------------------ helpers

    static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ApiException.BadRequest("INVALID_FILTER", field + " must be one of " + java.util.Arrays.toString(type.getEnumConstants()));
        }
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    private static String like(String s) {
        return s == null || s.isBlank() ? null : "%" + s.trim().toLowerCase(Locale.ROOT) + "%";
    }
}
