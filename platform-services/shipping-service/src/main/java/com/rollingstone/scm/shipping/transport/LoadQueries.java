package com.rollingstone.scm.shipping.transport;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.shipping.common.error.ApiException;
import com.rollingstone.scm.shipping.common.json.JsonSupport;
import com.rollingstone.scm.shipping.common.web.PageResponse;
import com.rollingstone.scm.shipping.common.web.Paging;
import com.rollingstone.scm.shipping.engine.CarrierSimulator;
import com.rollingstone.scm.shipping.engine.ShippingJournal;
import com.rollingstone.scm.shipping.shipment.Shipment;
import com.rollingstone.scm.shipping.shipment.ShipmentAddress;
import com.rollingstone.scm.shipping.shipment.ShipmentOrder;
import com.rollingstone.scm.shipping.shipment.ShipmentPackage;
import com.rollingstone.scm.shipping.tenant.TenantContext;

/** What people see of truck loads: shipments waiting for transport, loads, one load with everything on it. */
@Service
@Transactional(readOnly = true)
public class LoadQueries {

    private static final Sort NEWEST = Sort.by(Sort.Direction.DESC, "id");
    private static final Set<String> WORK = Set.of("LATE", "PROBLEMS", "INVOICE");

    private final TenantContext tenants;
    private final Shipment.Repository shipments;
    private final ShipmentOrder.Repository orders;
    private final ShipmentAddress.Repository addresses;
    private final ShipmentPackage.Repository packages;
    private final TransportLoad.Repository loads;
    private final LoadStop.Repository stops;
    private final TransportShipment.Repository onLoad;
    private final LoadPackage.Repository loaded;
    private final Tender.Repository tenders;
    private final TrackingEvent.Repository tracking;
    private final ProofOfDelivery.Repository proofs;
    private final PodShipment.Repository counts;
    private final TransportDiscrepancy.Repository discrepancies;
    private final FreightInvoice.Repository invoices;
    private final LoadStatusHistory.Repository history;
    private final JsonSupport json;
    private final Clock clock;

    public LoadQueries(TenantContext tenants, Shipment.Repository shipments, ShipmentOrder.Repository orders, ShipmentAddress.Repository addresses,
                       ShipmentPackage.Repository packages, TransportLoad.Repository loads, LoadStop.Repository stops, TransportShipment.Repository onLoad,
                       LoadPackage.Repository loaded, Tender.Repository tenders, TrackingEvent.Repository tracking, ProofOfDelivery.Repository proofs,
                       PodShipment.Repository counts, TransportDiscrepancy.Repository discrepancies, FreightInvoice.Repository invoices,
                       LoadStatusHistory.Repository history, JsonSupport json, Clock clock) {
        this.tenants = tenants;
        this.shipments = shipments;
        this.orders = orders;
        this.addresses = addresses;
        this.packages = packages;
        this.loads = loads;
        this.stops = stops;
        this.onLoad = onLoad;
        this.loaded = loaded;
        this.tenders = tenders;
        this.tracking = tracking;
        this.proofs = proofs;
        this.counts = counts;
        this.discrepancies = discrepancies;
        this.invoices = invoices;
        this.history = history;
        this.json = json;
        this.clock = clock;
    }

    /** OPEN shipments that are on no load, with what they weigh and where they go: the planner's choice. */
    public PageResponse<Map<String, Object>> waiting(String tenant, String facility, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(shipments.search(t, Shipment.Status.OPEN, "PARCEL", upper(facility), null, null, Paging.of(page, size, NEWEST)), s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("shipmentNumber", s.getShipmentNumber());
            m.put("orderNumber", orders.findByTenantIdAndShipmentIdOrderById(t, s.getId()).stream().findFirst().map(ShipmentOrder::getOrderNumber).orElse(null));
            m.put("facilityCode", s.getFacilityRef());
            m.put("customerCode", s.getDestinationRef());
            m.put("shipBy", s.getShipBy());
            m.put("shipTo", shipTo(s));
            List<ShipmentPackage> ps = packages.findByTenantIdAndShipmentIdOrderById(t, s.getId());
            m.put("packages", ps.size());
            m.put("toWeigh", ps.stream().filter(p -> p.getWeight() == null).count());
            m.put("weightKg", ShippingJournal.norm(ps.stream().filter(p -> p.getWeight() != null).map(p -> CarrierSimulator.toKg(p.getWeight(), p.getWeightUom()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(3, RoundingMode.HALF_UP)));
            return m;
        });
    }

    public PageResponse<Map<String, Object>> loads(String tenant, String status, String carrier, String q, String work, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        String w = upper(work);
        if (w != null && !WORK.contains(w)) {
            throw new ApiException.BadRequest("INVALID_FILTER", "work must be one of LATE, PROBLEMS, INVOICE");
        }
        TransportLoad.Status st = null;
        if (upper(status) != null) {
            try {
                st = TransportLoad.Status.valueOf(upper(status));
            } catch (IllegalArgumentException e) {
                throw new ApiException.BadRequest("INVALID_FILTER", "status must be one of " + java.util.Arrays.toString(TransportLoad.Status.values()));
            }
        }
        return PageResponse.of(loads.search(t, st, upper(carrier), q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%", w,
                LoadRules.earliestToday(clock), Paging.of(page, size, NEWEST)), this::summary);
    }

    public Map<String, Object> load(String tenant, String number) {
        String t = tenants.read(tenant).tenantId();
        return detail(loads.findByTenantIdAndLoadNumber(t, upper(number) == null ? "" : upper(number)).orElseThrow(() -> new ApiException.NotFound("Load", number)));
    }

    public Map<String, Object> loadById(long id) {
        return detail(loads.findById(id).orElseThrow());
    }

    /** Number and carrier's reference of the load a shipment is on, or null. */
    public Map<String, Object> loadOf(String tenantId, Long shipmentId) {
        return onLoad.findFirstByTenantIdAndShipmentIdAndStatusNot(tenantId, shipmentId, TransportShipment.Status.REMOVED)
                .flatMap(x -> loads.findById(x.getLoadId())).map(l -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("loadNumber", l.getLoadNumber());
                    m.put("carrierReference", l.getCarrierReference());
                    return m;
                }).orElse(null);
    }

    public Map<String, Object> dashboard(String tenant) {
        String t = tenants.read(tenant).tenantId();
        Map<String, Object> v = new LinkedHashMap<>();
        Map<String, Object> by = new LinkedHashMap<>();
        for (TransportLoad.Status s : TransportLoad.Status.values()) {
            by.put(s.name(), loads.countByTenantIdAndStatus(t, s));
        }
        v.put("loads", by);
        v.put("late", loads.search(t, null, null, null, "LATE", LoadRules.earliestToday(clock), PageRequest.of(0, 1)).getTotalElements());
        v.put("openProblems", discrepancies.countByTenantIdAndStatus(t, TransportDiscrepancy.Status.OPEN));
        v.put("invoicesToDecide", invoices.countByTenantIdAndStatus(t, FreightInvoice.Status.TO_DECIDE));
        return v;
    }

    private Map<String, Object> summary(TransportLoad l) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", l.getId());
        v.put("loadNumber", l.getLoadNumber());
        v.put("status", l.getStatus().name());
        v.put("facilityCode", l.getFacilityRef());
        v.put("destinationZone", l.getDestinationZone());
        v.put("mode", l.getMode());
        v.put("carrierCode", l.getCarrierRef());
        v.put("serviceCode", l.getCarrierServiceRef());
        v.put("carrierReference", l.getCarrierReference());
        v.put("agreedCost", ShippingJournal.norm(l.getAgreedCost()));
        v.put("currencyCode", l.getCurrency());
        v.put("weightKg", ShippingJournal.norm(l.getWeightKg()));
        v.put("pallets", l.getPalletCount());
        v.put("plannedPickup", l.getPlannedPickup());
        v.put("plannedDelivery", l.getPlannedDelivery());
        v.put("expectedDelivery", l.getExpectedDelivery());
        v.put("deliveredOn", l.getDeliveredOn());
        v.put("departedAt", l.getDepartedAt());
        v.put("daysLate", daysLate(l));
        v.put("shipmentCount", onLoad.findByTenantIdAndLoadIdOrderById(l.getTenantId(), l.getId()).stream().filter(x -> x.getStatus() != TransportShipment.Status.REMOVED).count());
        v.put("createdBy", l.getCreatedBy());
        v.put("createdAt", l.getCreatedAt());
        v.put("version", l.version());
        return v;
    }

    /** Days after the day agreed with the carrier: as delivered, or as it looks now while on the road; null when nobody can say yet. */
    private Long daysLate(TransportLoad l) {
        if (l.getPlannedDelivery() == null || l.getDepartedAt() == null) {
            return null;
        }
        java.time.LocalDate end = l.getDeliveredOn();
        if (end == null) {
            java.time.LocalDate today = LoadRules.earliestToday(clock);
            end = l.getExpectedDelivery() != null && l.getExpectedDelivery().isAfter(today) ? l.getExpectedDelivery() : today;
        }
        return Math.max(0, ChronoUnit.DAYS.between(l.getPlannedDelivery(), end));
    }

    private Map<String, Object> detail(TransportLoad l) {
        String t = l.getTenantId();
        Map<String, Object> v = summary(l);
        v.put("trailerNumber", l.getTrailerNumber());
        v.put("sealNumber", l.getSealNumber());
        List<TransportShipment> all = onLoad.findByTenantIdAndLoadIdOrderById(t, l.getId());
        List<TransportShipment> ts = all.stream().filter(x -> x.getStatus() != TransportShipment.Status.REMOVED).toList();
        Set<Long> on = loaded.findByTenantIdAndLoadIdOrderById(t, l.getId()).stream().map(LoadPackage::getPackageRef).collect(Collectors.toCollection(HashSet::new));
        Map<Long, PodShipment> countOf = ts.isEmpty() ? Map.of() : counts.findByTenantIdAndTransportShipmentIdInOrderById(t, ts.stream().map(TransportShipment::getId).toList())
                .stream().collect(Collectors.toMap(PodShipment::getTransportShipmentId, x -> x));
        List<LoadStop> ss = stops.findByTenantIdAndLoadIdOrderByStopNumber(t, l.getId());
        Map<Long, ProofOfDelivery> podOf = proofs.findByTenantIdAndStopIdInOrderById(t, ss.stream().map(LoadStop::getId).toList()).stream()
                .collect(Collectors.toMap(ProofOfDelivery::getStopId, x -> x));
        int packageCount = 0;
        List<Map<String, Object>> sv = new ArrayList<>();
        for (LoadStop s : ss) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("stopNumber", s.getStopNumber());
            m.put("status", s.getStatus().name());
            m.put("address", json.mapper().convertValue(json.read(s.getAddressSnapshot()), Map.class));
            m.put("deliveredOn", s.getDeliveredOn());
            ProofOfDelivery pod = podOf.get(s.getId());
            m.put("receivedBy", pod == null ? null : pod.getReceivedBy());
            m.put("comment", pod == null ? null : pod.getComment());
            m.put("recordedBy", pod == null ? null : pod.getCreatedBy());
            List<Map<String, Object>> xs = new ArrayList<>();
            for (TransportShipment x : ts) {
                if (!x.getStopId().equals(s.getId())) {
                    continue;
                }
                Map<String, Object> y = new LinkedHashMap<>();
                y.put("shipmentNumber", x.getShipmentNumber());
                y.put("orderNumber", x.getOrderNumber());
                y.put("status", x.getStatus().name());
                y.put("weightKg", ShippingJournal.norm(x.getWeightKg()));
                y.put("freightShare", l.getAgreedCost() == null ? null : LoadRules.share(l.getAgreedCost(), x.getWeightKg(), l.getWeightKg()));
                List<ShipmentPackage> ps = packages.findByTenantIdAndShipmentIdOrderById(t, x.getShipmentId());
                packageCount += ps.size();
                y.put("packageCount", ps.size());
                y.put("packages", ps.stream().map(p -> {
                    Map<String, Object> z = new LinkedHashMap<>();
                    z.put("packageCode", p.getPackageCode());
                    z.put("loaded", on.contains(p.getId()));
                    return z;
                }).toList());
                PodShipment c = countOf.get(x.getId());
                if (c != null) {
                    y.put("received", c.getReceivedPackages());
                    y.put("damaged", c.getDamagedPackages());
                    y.put("refused", c.getRefusedPackages());
                    y.put("missing", c.getMissingPackages());
                }
                xs.add(y);
            }
            m.put("shipments", xs);
            sv.add(m);
        }
        v.put("stops", sv);
        v.put("packageCount", packageCount);
        v.put("loadedCount", on.size());
        v.put("removedShipments", all.stream().filter(x -> x.getStatus() == TransportShipment.Status.REMOVED).map(TransportShipment::getShipmentNumber).toList());
        v.put("tenders", tenders.findByTenantIdAndLoadIdOrderByTenderNumber(t, l.getId()).stream().map(x -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tenderNumber", x.getTenderNumber());
            m.put("carrierCode", x.getCarrierRef());
            m.put("serviceCode", x.getCarrierServiceRef());
            m.put("mode", x.getMode());
            m.put("status", x.getStatus().name());
            m.put("price", ShippingJournal.norm(x.getOfferedCost()));
            m.put("currencyCode", x.getCurrency());
            m.put("quote", json.mapper().convertValue(json.read(x.getQuote()), Map.class));
            m.put("plannedDelivery", x.getPlannedDelivery());
            m.put("responseDue", x.getResponseDue());
            m.put("overdue", x.getStatus() == Tender.Status.OFFERED && x.getResponseDue().isBefore(clock.instant()));
            m.put("offeredAt", x.getCreatedAt());
            m.put("offeredBy", x.getCreatedBy());
            m.put("answeredAt", x.getAnsweredAt());
            m.put("answeredBy", x.getAnsweredBy());
            m.put("carrierReference", x.getCarrierReference());
            m.put("reason", x.getReason());
            return m;
        }).toList());
        v.put("tracking", tracking.findByTenantIdAndLoadIdOrderById(t, l.getId()).stream().map(x -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("eventType", x.getEventType());
            m.put("at", x.getOccurredAt());
            m.put("place", x.getPlace());
            m.put("expectedDelivery", x.getExpectedDelivery());
            m.put("comment", x.getComment());
            m.put("by", x.getCreatedBy());
            return m;
        }).toList());
        Map<Long, String> numberOf = new HashMap<>();
        all.forEach(x -> numberOf.put(x.getId(), x.getShipmentNumber()));
        v.put("problems", discrepancies.findByTenantIdAndLoadIdOrderById(t, l.getId()).stream().map(x -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", x.getId());
            m.put("shipmentNumber", numberOf.get(x.getTransportShipmentId()));
            m.put("type", x.getDiscrepancyType().name());
            m.put("packages", x.getPackages());
            m.put("status", x.getStatus().name());
            m.put("resolution", x.getResolution());
            m.put("resolvedAt", x.getResolvedAt());
            m.put("by", x.getUpdatedBy());
            return m;
        }).toList());
        v.put("invoices", invoices.findByTenantIdAndLoadIdOrderById(t, l.getId()).stream().map(x -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("invoiceNumber", x.getInvoiceNumber());
            m.put("carrierCode", x.getCarrierRef());
            m.put("amount", ShippingJournal.norm(x.getAmount()));
            m.put("agreedAmount", ShippingJournal.norm(x.getAgreedAmount()));
            m.put("difference", ShippingJournal.norm(x.getAmount().subtract(x.getAgreedAmount())));
            m.put("currencyCode", x.getCurrency());
            m.put("status", x.getStatus().name());
            m.put("reason", x.getReason());
            m.put("enteredBy", x.getCreatedBy());
            m.put("decidedBy", x.getDecidedBy());
            m.put("decidedAt", x.getDecidedAt());
            m.put("comment", x.getComment());
            return m;
        }).toList());
        v.put("history", history.findByTenantIdAndLoadIdOrderById(t, l.getId()).stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", h.getPreviousStatus());
            m.put("to", h.getNextStatus());
            m.put("at", h.getOccurredAt());
            m.put("by", h.getCreatedBy());
            m.put("reason", h.getReason());
            m.put("comment", h.getComment());
            return m;
        }).toList());
        return v;
    }

    private Map<?, ?> shipTo(Shipment s) {
        return addresses.findByTenantIdAndShipmentIdOrderById(s.getTenantId(), s.getId()).stream()
                .filter(a -> "SHIP_TO".equals(a.getAddressType()) && a.getAddressSnapshot() != null).findFirst()
                .map(a -> json.mapper().convertValue(json.read(a.getAddressSnapshot()), Map.class)).orElse(null);
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }
}
