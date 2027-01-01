package com.rollingstone.scm.shipping.transport;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.shipping.change.BusinessAudit;
import com.rollingstone.scm.shipping.common.error.ApiException;
import com.rollingstone.scm.shipping.common.json.JsonSupport;
import com.rollingstone.scm.shipping.common.security.Permission;
import com.rollingstone.scm.shipping.config.ScmShippingProperties;
import com.rollingstone.scm.shipping.engine.BodyCheck;
import com.rollingstone.scm.shipping.engine.CarrierSimulator;
import com.rollingstone.scm.shipping.engine.CommandRunner;
import com.rollingstone.scm.shipping.engine.CommandRunner.Ctx;
import com.rollingstone.scm.shipping.engine.Numbers;
import com.rollingstone.scm.shipping.engine.ShippingJournal;
import com.rollingstone.scm.shipping.engine.ShippingService;
import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.remote.RemoteServices;
import com.rollingstone.scm.shipping.shipment.Shipment;
import com.rollingstone.scm.shipping.shipment.ShipmentAddress;
import com.rollingstone.scm.shipping.shipment.ShipmentOrder;
import com.rollingstone.scm.shipping.shipment.ShipmentPackage;
import com.rollingstone.scm.shipping.tenant.TenantContext;
import com.rollingstone.scm.shipping.transport.LoadRequests.AnswerBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.CountBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.DeliveryBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.DepartBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.InvoiceBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.PackageBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.PlanBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.ReplanBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.TenderBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.TrackingBody;
import com.rollingstone.scm.shipping.transport.TransportLoad.Status;

/**
 * Transportation: shipments that go by truck instead of with the parcel carrier.
 *
 * <pre>
 * PLANNED --tender--> TENDERED --accepted--> BOOKED --first package--> LOADING --depart--> IN_TRANSIT
 *    ^                   | declined, withdrawn                                                | every stop signed
 *    \-------------------/                       CLOSED <--nothing open, invoice approved-- DELIVERED
 * </pre>
 *
 * A load can be cancelled until it departs; its shipments then wait again. The price is what carrier-master-service
 * works out from the carrier's contract at the moment of the tender, never what a caller sends. A shipment on a load has mode
 * FREIGHT: the parcel steps refuse it. Locks: the load first, then its shipments in id order, then packages.
 */
@Service
public class LoadService {

    static final String FREIGHT = "FREIGHT";
    private static final String PARCEL = "PARCEL";
    private static final int DEFAULT_ANSWER_HOURS = 4;

    private final CommandRunner runner;
    private final TenantContext tenants;
    private final RemoteServices remote;
    private final ShippingService shipping;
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
    private final ShippingJournal journal;
    private final Numbers numbers;
    private final BodyCheck check;
    private final JsonSupport json;
    private final ScmShippingProperties properties;
    private final Clock clock;

    public LoadService(CommandRunner runner, TenantContext tenants, RemoteServices remote, ShippingService shipping, Shipment.Repository shipments,
                       ShipmentOrder.Repository orders, ShipmentAddress.Repository addresses, ShipmentPackage.Repository packages, TransportLoad.Repository loads,
                       LoadStop.Repository stops, TransportShipment.Repository onLoad, LoadPackage.Repository loaded, Tender.Repository tenders,
                       TrackingEvent.Repository tracking, ProofOfDelivery.Repository proofs, PodShipment.Repository counts,
                       TransportDiscrepancy.Repository discrepancies, FreightInvoice.Repository invoices, LoadStatusHistory.Repository history,
                       ShippingJournal journal, Numbers numbers, BodyCheck check, JsonSupport json, ScmShippingProperties properties, Clock clock) {
        this.runner = runner;
        this.tenants = tenants;
        this.remote = remote;
        this.shipping = shipping;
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
        this.journal = journal;
        this.numbers = numbers;
        this.check = check;
        this.json = json;
        this.properties = properties;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ plan

    /** One load of OPEN, weighed shipments: one facility, one delivery area (carrier-master's transport zone), one stop per address. */
    public CommandRunner.Result plan(String tenant, String idempotencyKey, PlanBody raw) {
        PlanBody b = check.valid(raw == null ? new PlanBody(null, null, null) : raw);
        Set<String> wanted = new LinkedHashSet<>();
        b.shipmentNumbers().forEach(n -> wanted.add(n.trim().toUpperCase(Locale.ROOT)));
        String t = tenants.operate(tenant, Permission.PLAN_TRANSPORT).tenantId();
        requirePickup(b.pickupDate());
        // the delivery area of every address: asked with no transaction open
        String zone = null;
        String zoneOf = null;
        TreeSet<Long> ids = new TreeSet<>(); // only the ids leave this loop: what the locks protect is read again under them
        for (String number : wanted) {
            Shipment s = shipments.findByTenantIdAndShipmentNumber(t, number).orElseThrow(() -> new ApiException.NotFound("Shipment", number));
            ids.add(s.getId());
            JsonNode to = shipTo(s);
            String z = to == null ? null : remote.transportZone(t, text(to, "countryCode"), text(to, "postalCode"));
            if (z == null) {
                throw new ApiException.BusinessRule(to == null ? "NO_SHIP_TO" : "NO_TRANSPORT_ZONE", to == null ? number + " has no delivery address"
                        : number + " goes to " + text(to, "postalCode") + " " + text(to, "city") + ": no carrier zone covers it in carrier-master. Send it as a parcel, or set the zone up");
            }
            if (zone != null && !zone.equals(z)) {
                throw new ApiException.BusinessRule("DIFFERENT_DESTINATIONS", number + " goes to " + z + " but " + zoneOf + " goes to " + zone
                        + ": one load serves one delivery area. Plan a load for each");
            }
            zone = z;
            zoneOf = number;
        }
        String area = zone;
        return runner.run(tenant, Permission.PLAN_TRANSPORT, "load.plan", idempotencyKey, null, null, b, ctx -> {
            List<Shipment> ss = new ArrayList<>();
            for (Long id : ids) {
                ss.add(shipments.lockById(id));
            }
            String facility = ss.get(0).getFacilityRef();
            Map<Long, BigDecimal> kg = new HashMap<>();
            for (Shipment s : ss) {
                String n = s.getShipmentNumber();
                if (FREIGHT.equals(s.getMode())) {
                    throw new ApiException.Conflict("ON_A_LOAD", n + " is on a load already");
                }
                if (s.getStatus() != Shipment.Status.OPEN) {
                    throw new ApiException.Conflict("INVALID_TRANSITION", n + " is " + s.getStatus() + ": only an OPEN shipment goes on a load");
                }
                if (!facility.equals(s.getFacilityRef())) {
                    throw new ApiException.BusinessRule("DIFFERENT_FACILITIES", n + " leaves from " + s.getFacilityRef() + ", not from " + facility + ": one load leaves from one facility");
                }
                List<ShipmentPackage> ps = packages.findByTenantIdAndShipmentIdOrderById(t, s.getId());
                if (ps.isEmpty() || ps.stream().anyMatch(p -> p.getWeight() == null)) {
                    throw new ApiException.BusinessRule("PACKAGE_NOT_WEIGHED", "Weigh every package of " + n + " first: carriers price by weight");
                }
                kg.put(s.getId(), ps.stream().map(p -> CarrierSimulator.toKg(p.getWeight(), p.getWeightUom())).reduce(BigDecimal.ZERO, BigDecimal::add)
                        .setScale(3, RoundingMode.HALF_UP));
            }
            TransportLoad l = new TransportLoad(t, numbers.next("TL"), facility, area);
            l.setStatus(Status.PLANNED);
            l.setWeightKg(kg.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add));
            l.setPalletCount(b.pallets());
            l.setPlannedPickup(b.pickupDate());
            l.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            loads.saveAndFlush(l);
            Map<String, LoadStop> byAddress = new LinkedHashMap<>();
            ss.sort(Comparator.comparing((Shipment s) -> String.valueOf(text(shipTo(s), "postalCode"))).thenComparing(Shipment::getId));
            for (Shipment s : ss) {
                JsonNode to = shipTo(s);
                String address = json.write(to);
                LoadStop stop = byAddress.computeIfAbsent(address, a -> {
                    LoadStop x = new LoadStop(t, l.getId(), byAddress.size() + 1, a);
                    x.setStatus(LoadStop.Status.PLANNED);
                    x.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                    return stops.saveAndFlush(x);
                });
                TransportShipment x = new TransportShipment(t, l.getId(), stop.getId(), s.getId(), s.getShipmentNumber(), order(s).getOrderNumber(),
                        packages.findByTenantIdAndShipmentIdOrderById(t, s.getId()).size(), "SHIPPING", kg.get(s.getId()));
                x.setStatus(TransportShipment.Status.ON_LOAD);
                x.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                onLoad.saveAndFlush(x);
                s.setMode(FREIGHT);
                s.setCarrierRef(null);
                s.setCarrierServiceRef(null);
                s.touch(ctx.who(), ctx.now());
                shipments.saveAndFlush(s);
            }
            changed(ctx, l, null, "PLANNED", null, "TransportLoadPlanned", BusinessAudit.Operation.CREATE, Map.of());
            return l.getId();
        });
    }

    /** Another pick-up day or number of pallets, while no carrier is asked. */
    public long replan(String tenant, String number, ReplanBody raw) {
        ReplanBody b = check.valid(raw == null ? new ReplanBody(null, null) : raw);
        requirePickup(b.pickupDate());
        return runner.decide(tenant, Permission.PLAN_TRANSPORT, number, b, ctx -> {
            TransportLoad l = locked(ctx, number);
            require(l, "change its pick-up day", Status.PLANNED);
            l.setPlannedPickup(b.pickupDate());
            l.setPalletCount(b.pallets());
            changed(ctx, l, l.getStatus(), "REPLANNED", null, "TransportLoadReplanned", BusinessAudit.Operation.UPDATE, Map.of());
            return l.getId();
        });
    }

    private void requirePickup(LocalDate day) {
        if (day.isBefore(LoadRules.earliestToday(clock))) {
            throw new ApiException.BusinessRule("PICKUP_IN_THE_PAST", "The pick-up day " + day + " is over: choose today or later");
        }
        if (day.isAfter(LoadRules.latestToday(clock).plusDays(366))) {
            throw new ApiException.BusinessRule("PICKUP_TOO_FAR", "The pick-up day " + day + " is more than a year away");
        }
    }

    // ------------------------------------------------------------------ prices and tender

    /** What the carriers with a contract ask for this load, cheapest first; the ones that cannot take it with the reason. */
    public List<Map<String, Object>> quotes(String tenant, String number, BigDecimal fuelIndex) {
        String t = tenants.read(tenant).tenantId();
        if (fuelIndex != null && (fuelIndex.signum() <= 0 || fuelIndex.compareTo(BigDecimal.valueOf(1000)) > 0)) {
            throw new ApiException.BadRequest("INVALID_FUEL_INDEX", "fuelIndex must be a diesel price above 0 and at most 1000");
        }
        return quotes(t, load(t, number), fuelIndex);
    }

    private List<Map<String, Object>> quotes(String t, TransportLoad l, BigDecimal fuelIndex) {
        JsonNode to = stops.findByTenantIdAndLoadIdOrderByStopNumber(t, l.getId()).stream().filter(s -> s.getStatus() != LoadStop.Status.CANCELLED)
                .reduce((a, b) -> b).map(s -> json.read(s.getAddressSnapshot())).orElseThrow();
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode o : remote.freightOptions(t, l.getFacilityRef(), text(to, "countryCode"), text(to, "postalCode"), l.getWeightKg(), l.getPalletCount(),
                l.getPlannedPickup(), fuelIndex)) {
            String mode = text(o, "mode");
            if (mode == null || PARCEL.equals(mode) || "COURIER".equals(mode)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> m = json.mapper().convertValue(o, LinkedHashMap.class);
            out.add(m);
        }
        return out;
    }

    /** Offers a PLANNED load to one carrier service, at the price its contract gives now. */
    public long tender(String tenant, String number, TenderBody raw) {
        TenderBody b0 = raw == null ? new TenderBody(null, null, null, null) : raw;
        TenderBody b = check.valid(new TenderBody(upper(b0.carrierCode()), upper(b0.serviceCode()), b0.fuelIndex(), b0.answerWithinHours()));
        String t = tenants.operate(tenant, Permission.PLAN_TRANSPORT).tenantId();
        TransportLoad seen = load(t, number);
        require(seen, "offer it to a carrier", Status.PLANNED);
        requirePickup(seen.getPlannedPickup());
        long version = seen.version();
        Map<String, Object> q = quotes(t, seen, b.fuelIndex()).stream()
                .filter(o -> b.carrierCode().equals(o.get("carrierCode")) && b.serviceCode().equals(o.get("serviceCode"))).findFirst()
                .orElseThrow(() -> new ApiException.BusinessRule("CARRIER_NOT_OFFERED", b.carrierCode() + "/" + b.serviceCode() + " has no freight service to "
                        + seen.getDestinationZone() + " in carrier-master"));
        if (!Boolean.TRUE.equals(q.get("eligible"))) {
            throw new ApiException.BusinessRule("CARRIER_NOT_ELIGIBLE", b.carrierCode() + "/" + b.serviceCode() + " cannot take this load: " + q.get("reasons"));
        }
        return runner.decide(tenant, Permission.PLAN_TRANSPORT, number, b, ctx -> {
            TransportLoad l = locked(ctx, number);
            require(l, "offer it to a carrier", Status.PLANNED);
            if (l.version() != version) {
                throw new ApiException.Conflict("LOAD_CHANGED", number + " changed while the price was worked out: look at it again");
            }
            int n = tenders.findByTenantIdAndLoadIdOrderByTenderNumber(t, l.getId()).size() + 1;
            Tender x = new Tender(t, l.getId(), b.carrierCode(), b.serviceCode(), (String) q.get("mode"), n, ShippingJournal.bytes(UUID.randomUUID()),
                    new BigDecimal(q.get("total").toString()), (String) q.get("currencyCode"), json.write(q), LocalDate.parse(q.get("deliveryDate").toString()),
                    ctx.now().plus(Duration.ofHours(b.answerWithinHours() == null ? DEFAULT_ANSWER_HOURS : b.answerWithinHours())));
            x.setStatus(Tender.Status.OFFERED);
            x.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            tenders.saveAndFlush(x);
            l.setStatus(Status.TENDERED);
            changed(ctx, l, Status.PLANNED, "TENDERED", b.carrierCode() + "/" + b.serviceCode(), "TransportLoadTendered", BusinessAudit.Operation.UPDATE, tenderData(x));
            return l.getId();
        });
    }

    /** The carrier's answer to the open tender. Accepted: the load is BOOKED and its shipments show the carrier and its reference. */
    public long answer(String tenant, String number, int tenderNumber, AnswerBody raw) {
        AnswerBody b0 = check.valid(raw == null ? new AnswerBody(null, null, null) : raw);
        AnswerBody b = new AnswerBody(b0.accepted(), blank(b0.carrierReference()), blank(b0.reason()));
        if (b.accepted() && b.carrierReference() == null) {
            throw new ApiException.BusinessRule("CARRIER_REFERENCE_REQUIRED", "Enter the carrier's own reference (PRO number): it is how everybody asks for this load");
        }
        if (!b.accepted() && b.reason() == null) {
            throw new ApiException.BusinessRule("REASON_REQUIRED", "Say why the carrier declined");
        }
        return runner.decide(tenant, Permission.PLAN_TRANSPORT, number, b, ctx -> {
            TransportLoad l = locked(ctx, number);
            Tender x = openTender(ctx, l, tenderNumber);
            x.setStatus(b.accepted() ? Tender.Status.ACCEPTED : Tender.Status.DECLINED);
            x.setAnsweredAt(ctx.now());
            x.setAnsweredBy(ctx.who());
            x.setCarrierReference(b.carrierReference());
            x.setReason(b.reason());
            x.touch(ctx.who(), ctx.now());
            tenders.saveAndFlush(x);
            if (!b.accepted()) {
                l.setStatus(Status.PLANNED);
                changed(ctx, l, Status.TENDERED, "DECLINED", x.getCarrierRef() + ": " + b.reason(), "TransportLoadDeclined", BusinessAudit.Operation.UPDATE, tenderData(x));
                return l.getId();
            }
            l.setStatus(Status.BOOKED);
            l.setMode(x.getMode());
            l.setCarrierRef(x.getCarrierRef());
            l.setCarrierServiceRef(x.getCarrierServiceRef());
            l.setCarrierReference(b.carrierReference());
            l.setAgreedCost(x.getOfferedCost());
            l.setCurrency(x.getCurrency());
            l.setPlannedDelivery(x.getPlannedDelivery());
            l.setExpectedDelivery(x.getPlannedDelivery());
            changed(ctx, l, Status.TENDERED, "ACCEPTED", x.getCarrierRef() + ", reference " + b.carrierReference(), "TransportLoadBooked", BusinessAudit.Operation.UPDATE, tenderData(x));
            for (Shipment s : lockedShipments(ctx, live(ctx, l))) {
                s.setCarrierRef(l.getCarrierRef());
                s.setCarrierServiceRef(l.getCarrierServiceRef());
                move(ctx, s, Shipment.Status.BOOKED, "LOAD_BOOKED", l.getLoadNumber());
                Map<String, Object> data = shipmentData(l, s);
                data.put("bookingReference", l.getCarrierReference());
                data.put("packages", packages.findByTenantIdAndShipmentIdOrderById(ctx.tenantId(), s.getId()).stream()
                        .map(p -> Map.of("packageCode", p.getPackageCode(), "trackingNumber", l.getCarrierReference())).toList());
                shipmentEvent(ctx, s, "ShipmentBooked", "book", null, data);
            }
            return l.getId();
        });
    }

    /** Takes an unanswered offer back; the load can be offered to somebody else. */
    public long withdraw(String tenant, String number, int tenderNumber, String comment) {
        String c = blank(comment);
        return runner.decide(tenant, Permission.PLAN_TRANSPORT, number, c, ctx -> {
            TransportLoad l = locked(ctx, number);
            Tender x = openTender(ctx, l, tenderNumber);
            withdraw(ctx, x, c);
            l.setStatus(Status.PLANNED);
            changed(ctx, l, Status.TENDERED, "WITHDRAWN", c, "TransportTenderWithdrawn", BusinessAudit.Operation.UPDATE, tenderData(x));
            return l.getId();
        });
    }

    private void withdraw(Ctx ctx, Tender x, String comment) {
        x.setStatus(Tender.Status.WITHDRAWN);
        x.setReason(comment);
        x.setAnsweredAt(ctx.now());
        x.touch(ctx.who(), ctx.now());
        tenders.saveAndFlush(x);
    }

    private Tender openTender(Ctx ctx, TransportLoad l, int tenderNumber) {
        Tender x = tenders.findByTenantIdAndLoadIdOrderByTenderNumber(ctx.tenantId(), l.getId()).stream().filter(y -> y.getTenderNumber() == tenderNumber).findFirst()
                .orElseThrow(() -> new ApiException.NotFound("Tender", tenderNumber + " of load " + l.getLoadNumber()));
        if (x.getStatus() != Tender.Status.OFFERED) {
            throw new ApiException.Conflict("INVALID_TRANSITION", "Tender " + tenderNumber + " of " + l.getLoadNumber() + " is " + x.getStatus() + " already");
        }
        return x;
    }

    // ------------------------------------------------------------------ cancel, take off

    /** The whole load is off, before it departs: its shipments are OPEN again and can go on another load or as parcels. */
    public long cancel(String tenant, String number, String comment) {
        String c = reason(comment, "Say why the load is cancelled");
        return runner.decide(tenant, Permission.PLAN_TRANSPORT, number, c, ctx -> {
            TransportLoad l = locked(ctx, number);
            require(l, "cancel it", Status.PLANNED, Status.TENDERED, Status.BOOKED, Status.LOADING);
            Status before = l.getStatus();
            for (Tender x : tenders.findByTenantIdAndLoadIdOrderByTenderNumber(ctx.tenantId(), l.getId())) {
                if (x.getStatus() == Tender.Status.OFFERED) {
                    withdraw(ctx, x, c);
                }
            }
            List<TransportShipment> ts = live(ctx, l);
            for (Shipment s : lockedShipments(ctx, ts)) {
                release(ctx, l, s, c);
            }
            ts.forEach(x -> off(ctx, x));
            for (LoadStop s : stops.findByTenantIdAndLoadIdOrderByStopNumber(ctx.tenantId(), l.getId())) {
                cancel(ctx, s);
            }
            loaded.deleteAll(loaded.findByTenantIdAndLoadIdOrderById(ctx.tenantId(), l.getId()));
            l.setStatus(Status.CANCELLED);
            changed(ctx, l, before, "CANCELLED", c, "TransportLoadCancelled", BusinessAudit.Operation.UPDATE, Map.of());
            return l.getId();
        });
    }

    /** One shipment stays behind. The agreed price stays: with a contract by weight the invoice will be lower. */
    public long takeOff(String tenant, String number, String shipmentNumber, String comment) {
        String c = reason(comment, "Say why the shipment stays behind");
        return runner.decide(tenant, Permission.PLAN_TRANSPORT, number, c, ctx -> {
            TransportLoad l = locked(ctx, number);
            require(l, "take a shipment off", Status.PLANNED, Status.BOOKED, Status.LOADING);
            List<TransportShipment> ts = live(ctx, l);
            TransportShipment x = ts.stream().filter(y -> y.getShipmentNumber().equals(upper(shipmentNumber))).findFirst()
                    .orElseThrow(() -> new ApiException.NotFound("Shipment", shipmentNumber + " on load " + number));
            if (ts.size() == 1) {
                throw new ApiException.Conflict("LAST_SHIPMENT", x.getShipmentNumber() + " is the only shipment of " + number + ": cancel the load instead");
            }
            release(ctx, l, lockedShipments(ctx, List.of(x)).get(0), c);
            off(ctx, x);
            loaded.deleteAll(loaded.findByTenantIdAndLoadIdOrderById(ctx.tenantId(), l.getId()).stream().filter(p -> p.getTransportShipmentId().equals(x.getId())).toList());
            if (ts.stream().noneMatch(y -> y != x && y.getStopId().equals(x.getStopId()))) {
                cancel(ctx, stops.findById(x.getStopId()).orElseThrow());
            }
            l.setWeightKg(l.getWeightKg().subtract(x.getWeightKg()));
            changed(ctx, l, l.getStatus(), "SHIPMENT_REMOVED", x.getShipmentNumber() + ": " + c, "TransportShipmentRemoved", BusinessAudit.Operation.UPDATE,
                    Map.of("shipmentNumber", x.getShipmentNumber()));
            return l.getId();
        });
    }

    private void release(Ctx ctx, TransportLoad l, Shipment s, String comment) {
        boolean booked = s.getStatus() == Shipment.Status.BOOKED;
        Map<String, Object> data = shipmentData(l, s);
        s.setMode(PARCEL);
        s.setCarrierRef(null);
        s.setCarrierServiceRef(null);
        move(ctx, s, Shipment.Status.OPEN, "TAKEN_OFF_LOAD", l.getLoadNumber() + ": " + comment);
        if (booked) {
            data.put("status", s.getStatus().name());
            data.put("bookingReference", l.getCarrierReference());
            shipmentEvent(ctx, s, "ShipmentBookingVoided", "void", comment, data);
        }
    }

    private void off(Ctx ctx, TransportShipment x) {
        x.setStatus(TransportShipment.Status.REMOVED);
        x.touch(ctx.who(), ctx.now());
        onLoad.saveAndFlush(x);
    }

    private void cancel(Ctx ctx, LoadStop s) {
        s.setStatus(LoadStop.Status.CANCELLED);
        s.touch(ctx.who(), ctx.now());
        stops.saveAndFlush(s);
    }

    // ------------------------------------------------------------------ load and depart

    /** A package is scanned onto the truck. */
    public long loadPackage(String tenant, String number, PackageBody raw) {
        PackageBody b = check.valid(new PackageBody(raw == null ? null : upper(raw.packageCode())));
        return runner.decide(tenant, Permission.SHIP, number, b, ctx -> {
            TransportLoad l = locked(ctx, number);
            require(l, "load packages", Status.BOOKED, Status.LOADING);
            TransportShipment owner = null;
            ShipmentPackage p = null;
            for (TransportShipment x : live(ctx, l)) {
                ShipmentPackage y = packages.findByTenantIdAndShipmentIdAndPackageCode(ctx.tenantId(), x.getShipmentId(), b.packageCode()).orElse(null);
                if (y != null) {
                    owner = x;
                    p = y;
                }
            }
            if (p == null) {
                throw new ApiException.BusinessRule("NOT_ON_THIS_LOAD", "Package " + b.packageCode() + " does not belong on " + number + ": leave it on the dock");
            }
            long id = p.getId();
            if (loaded.findByTenantIdAndLoadIdOrderById(ctx.tenantId(), l.getId()).stream().anyMatch(y -> y.getPackageRef() == id)) {
                throw new ApiException.Conflict("ALREADY_LOADED", "Package " + b.packageCode() + " is on the truck already");
            }
            LoadPackage lp = new LoadPackage(ctx.tenantId(), l.getId(), owner.getId(), id, p.getPackageCode(), ctx.now());
            lp.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            loaded.saveAndFlush(lp);
            Status before = l.getStatus();
            l.setStatus(Status.LOADING);
            changed(ctx, l, before, "LOADING_STARTED", null, "TransportPackageLoaded", BusinessAudit.Operation.UPDATE, Map.of("packageCode", p.getPackageCode()));
            return l.getId();
        });
    }

    /** The truck leaves with every package on it: the shipments are SHIPPED, the warehouse and order management are told. */
    public long depart(String tenant, String number, DepartBody raw) {
        DepartBody b = check.valid(raw == null ? new DepartBody(null, null) : new DepartBody(upper(raw.trailerNumber()), upper(raw.sealNumber())));
        return runner.decide(tenant, Permission.SUPERVISE, number, b, ctx -> {
            TransportLoad l = locked(ctx, number);
            require(l, "let it depart", Status.BOOKED, Status.LOADING);
            List<TransportShipment> ts = live(ctx, l);
            Set<Long> on = new LinkedHashSet<>();
            loaded.findByTenantIdAndLoadIdOrderById(ctx.tenantId(), l.getId()).forEach(p -> on.add(p.getPackageRef()));
            List<String> left = new ArrayList<>();
            for (TransportShipment x : ts) {
                packages.findByTenantIdAndShipmentIdOrderById(ctx.tenantId(), x.getShipmentId()).stream().filter(p -> !on.contains(p.getId()))
                        .forEach(p -> left.add(p.getPackageCode() + " (" + x.getShipmentNumber() + ")"));
            }
            if (!left.isEmpty()) {
                throw new ApiException.Conflict("PACKAGES_NOT_LOADED", "Not on the truck yet: " + String.join(", ", left.subList(0, Math.min(10, left.size())))
                        + (left.size() > 10 ? " and " + (left.size() - 10) + " more" : "") + ". Load them, or take their shipment off the load");
            }
            Status before = l.getStatus();
            l.setStatus(Status.IN_TRANSIT);
            l.setTrailerNumber(b.trailerNumber());
            l.setSealNumber(b.sealNumber());
            l.setDepartedAt(ctx.now());
            changed(ctx, l, before, "DEPARTED", "trailer " + b.trailerNumber() + ", seal " + b.sealNumber(), "TransportLoadDeparted", BusinessAudit.Operation.UPDATE,
                    Map.of("trailerNumber", b.trailerNumber(), "sealNumber", b.sealNumber()));
            for (Shipment s : lockedShipments(ctx, ts)) {
                shipping.leaves(ctx, s, Shipment.Status.BOOKED, "LOAD_DEPARTED", l.getLoadNumber(), Map.of("loadNumber", l.getLoadNumber()), l.getCarrierReference());
            }
            for (TransportShipment x : ts) {
                x.setStatus(TransportShipment.Status.IN_TRANSIT);
                x.touch(ctx.who(), ctx.now());
                onLoad.saveAndFlush(x);
            }
            return l.getId();
        });
    }

    // ------------------------------------------------------------------ on the way, delivered

    public long track(String tenant, String number, TrackingBody raw) {
        TrackingBody b0 = raw == null ? new TrackingBody(null, null, null, null) : raw;
        TrackingBody b = check.valid(new TrackingBody(upper(b0.eventType()), blank(b0.place()), b0.expectedDelivery(), blank(b0.comment())));
        boolean delayed = "DELAYED".equals(b.eventType());
        if (delayed && b.expectedDelivery() == null) {
            throw new ApiException.BusinessRule("NEW_DATE_REQUIRED", "A delay needs the new day of delivery");
        }
        if (!delayed && b.expectedDelivery() != null) {
            throw new ApiException.BusinessRule("DATE_ONLY_WITH_DELAY", "Report a new day of delivery as DELAYED");
        }
        if (!delayed && b.place() == null && b.comment() == null) {
            throw new ApiException.BusinessRule("NOTHING_REPORTED", "Say where the truck is, or what happened");
        }
        return runner.decide(tenant, Permission.FOLLOW_TRANSPORT, number, b, ctx -> {
            TransportLoad l = locked(ctx, number);
            require(l, "report its progress", Status.IN_TRANSIT);
            if (delayed && (b.expectedDelivery().isBefore(LoadRules.earliestToday(clock)) || b.expectedDelivery().isAfter(LoadRules.latestToday(clock).plusDays(366)))) {
                throw new ApiException.BusinessRule("IMPOSSIBLE_DATE", "The new day of delivery must be today or later, within a year");
            }
            TrackingEvent e = new TrackingEvent(ctx.tenantId(), l.getId(), "PEOPLE", UUID.randomUUID().toString(), b.eventType(), ctx.now(), ctx.now(), b.place(),
                    b.expectedDelivery(), b.comment());
            e.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            tracking.save(e);
            if (delayed) {
                l.setExpectedDelivery(b.expectedDelivery());
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("place", b.place());
            data.put("expectedDelivery", str(l.getExpectedDelivery()));
            changed(ctx, l, l.getStatus(), b.eventType(), b.comment(), delayed ? "TransportLoadDelayed" : "TransportLoadProgress", BusinessAudit.Operation.UPDATE, data);
            return l.getId();
        });
    }

    /** The receiver of a stop signed: what was counted of every shipment of that stop. What was damaged, refused or missing opens a problem to settle. */
    public long deliver(String tenant, String number, int stopNumber, DeliveryBody raw) {
        DeliveryBody b = check.valid(raw == null ? new DeliveryBody(null, null, null, null) : raw);
        return runner.decide(tenant, Permission.FOLLOW_TRANSPORT, number, b, ctx -> {
            String t = ctx.tenantId();
            TransportLoad l = locked(ctx, number);
            require(l, "record a delivery", Status.IN_TRANSIT);
            List<LoadStop> all = stops.findByTenantIdAndLoadIdOrderByStopNumber(t, l.getId());
            LoadStop stop = all.stream().filter(s -> s.getStopNumber() == stopNumber).findFirst().orElseThrow(() -> new ApiException.NotFound("Stop", stopNumber + " of load " + number));
            if (stop.getStatus() != LoadStop.Status.PLANNED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Stop " + stopNumber + " of " + number + " is " + stop.getStatus() + " already");
            }
            if (b.deliveredOn().isAfter(LoadRules.latestToday(clock)) || b.deliveredOn().isBefore(l.getDepartedAt().atOffset(ZoneOffset.ofHours(-12)).toLocalDate())) {
                throw new ApiException.BusinessRule("IMPOSSIBLE_DATE", "The day of delivery must lie between the departure and today");
            }
            Map<String, CountBody> counted = new LinkedHashMap<>();
            for (CountBody c : b.shipments()) {
                if (counted.put(upper(c.shipmentNumber()), c) != null) {
                    throw new ApiException.BusinessRule("DUPLICATE_SHIPMENT", c.shipmentNumber() + " is named twice");
                }
            }
            List<TransportShipment> here = live(ctx, l).stream().filter(x -> x.getStopId().equals(stop.getId())).toList();
            ProofOfDelivery pod = new ProofOfDelivery(t, stop.getId(), ShippingJournal.bytes(UUID.randomUUID()), b.deliveredOn(), b.receivedBy().trim(), blank(b.comment()), "SIGNED");
            pod.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            proofs.saveAndFlush(pod);
            Map<Long, LoadRules.Count> result = new HashMap<>();
            for (TransportShipment x : here) {
                CountBody c = counted.remove(x.getShipmentNumber());
                if (c == null) {
                    throw new ApiException.BusinessRule("SHIPMENT_NOT_COUNTED", "Say how many packages of " + x.getShipmentNumber() + " were received");
                }
                LoadRules.Count n = LoadRules.count(x.getPackageCount(), c.received(), nz(c.damaged()), nz(c.refused()));
                if (n == null) {
                    throw new ApiException.BusinessRule("COUNT_DOES_NOT_FIT", x.getShipmentNumber() + " has " + x.getPackageCount() + " package(s): received "
                            + c.received() + " (" + nz(c.damaged()) + " of them damaged) and refused " + nz(c.refused()) + " cannot be right");
                }
                result.put(x.getShipmentId(), n);
                PodShipment ps = new PodShipment(t, pod.getId(), x.getId(), n.received(), n.damaged(), n.refused(), n.missing());
                ps.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                counts.save(ps);
                problem(ctx, l, x, pod, TransportDiscrepancy.Type.DAMAGED, n.damaged());
                problem(ctx, l, x, pod, TransportDiscrepancy.Type.REFUSED, n.refused());
                problem(ctx, l, x, pod, TransportDiscrepancy.Type.MISSING, n.missing());
                x.setStatus(TransportShipment.Status.DELIVERED);
                x.touch(ctx.who(), ctx.now());
                onLoad.saveAndFlush(x);
            }
            if (!counted.isEmpty()) {
                throw new ApiException.BusinessRule("NOT_AT_THIS_STOP", String.join(", ", counted.keySet()) + " is not delivered at stop " + stopNumber + " of " + number);
            }
            stop.setStatus(LoadStop.Status.DELIVERED);
            stop.setDeliveredOn(b.deliveredOn());
            stop.touch(ctx.who(), ctx.now());
            stops.saveAndFlush(stop);
            for (Shipment s : lockedShipments(ctx, here)) {
                LoadRules.Count n = result.get(s.getId());
                s.touch(ctx.who(), ctx.now());
                shipments.saveAndFlush(s);
                Map<String, Object> data = shipmentData(l, s);
                data.put("deliveredOn", b.deliveredOn().toString());
                data.put("receivedBy", b.receivedBy().trim());
                data.put("receivedPackages", n.received());
                data.put("damagedPackages", n.damaged());
                data.put("refusedPackages", n.refused());
                data.put("missingPackages", n.missing());
                shipmentEvent(ctx, s, "ShipmentDelivered", "deliver", blank(b.comment()), data);
            }
            boolean last = all.stream().noneMatch(s -> s.getStatus() == LoadStop.Status.PLANNED);
            if (last) {
                l.setStatus(Status.DELIVERED);
                l.setDeliveredOn(all.stream().map(LoadStop::getDeliveredOn).filter(java.util.Objects::nonNull).max(Comparator.naturalOrder()).orElse(b.deliveredOn()));
            }
            changed(ctx, l, Status.IN_TRANSIT, last ? "DELIVERED" : "STOP_DELIVERED", "stop " + stopNumber + ", signed by " + b.receivedBy().trim(),
                    last ? "TransportLoadDelivered" : "TransportStopDelivered", BusinessAudit.Operation.UPDATE, Map.of("stopNumber", stopNumber));
            return l.getId();
        });
    }

    private void problem(Ctx ctx, TransportLoad l, TransportShipment x, ProofOfDelivery pod, TransportDiscrepancy.Type type, int n) {
        if (n > 0) {
            TransportDiscrepancy d = new TransportDiscrepancy(ctx.tenantId(), l.getId(), x.getId(), pod.getId(), type, n);
            d.setStatus(TransportDiscrepancy.Status.OPEN);
            d.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            discrepancies.save(d);
        }
    }

    /** Somebody says how a delivery problem was settled (goods returned, claim sent to the carrier ...). */
    public long settle(String tenant, String number, long discrepancyId, String comment) {
        String c = reason(comment, "Say how it was settled");
        return runner.decide(tenant, Permission.FOLLOW_TRANSPORT, number, c, ctx -> {
            TransportLoad l = locked(ctx, number);
            TransportDiscrepancy d = discrepancies.findByTenantIdAndLoadIdOrderById(ctx.tenantId(), l.getId()).stream().filter(x -> x.getId() == discrepancyId).findFirst()
                    .orElseThrow(() -> new ApiException.NotFound("Delivery problem", discrepancyId + " of load " + number));
            if (d.getStatus() != TransportDiscrepancy.Status.OPEN) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Delivery problem " + discrepancyId + " is settled already");
            }
            d.setStatus(TransportDiscrepancy.Status.RESOLVED);
            d.setResolution(c);
            d.setResolvedAt(ctx.now());
            d.touch(ctx.who(), ctx.now());
            discrepancies.saveAndFlush(d);
            changed(ctx, l, l.getStatus(), "PROBLEM_SETTLED", c, "TransportProblemSettled", BusinessAudit.Operation.UPDATE, Map.of("problem", d.getDiscrepancyType().name()));
            closeWhenDone(ctx, l);
            return l.getId();
        });
    }

    // ------------------------------------------------------------------ the carrier's invoice

    /**
     * The carrier's invoice of a DELIVERED load. Not above the agreed price (plus tolerance) and nothing open: approved at once;
     * otherwise it waits for a person who neither made the deal nor entered the invoice.
     */
    public long invoice(String tenant, String number, InvoiceBody raw) {
        InvoiceBody b0 = raw == null ? new InvoiceBody(null, null, null) : raw;
        InvoiceBody b = check.valid(new InvoiceBody(upper(b0.invoiceNumber()), b0.amount(), upper(b0.currencyCode())));
        BigDecimal tolerance = properties.transport().invoiceTolerancePercent();
        return runner.decide(tenant, Permission.ENTER_FREIGHT_INVOICE, number, b, ctx -> {
            String t = ctx.tenantId();
            TransportLoad l = locked(ctx, number);
            require(l, "enter the carrier's invoice", Status.DELIVERED);
            if (!b.currencyCode().equals(l.getCurrency())) {
                throw new ApiException.BusinessRule("WRONG_CURRENCY", "The price was agreed in " + l.getCurrency() + ", the invoice says " + b.currencyCode());
            }
            if (invoices.findByTenantIdAndLoadIdOrderById(t, l.getId()).stream().anyMatch(i -> i.getStatus() != FreightInvoice.Status.DISPUTED)) {
                throw new ApiException.Conflict("INVOICE_EXISTS", number + " has an invoice already");
            }
            if (invoices.existsByTenantIdAndCarrierRefAndInvoiceNumber(t, l.getCarrierRef(), b.invoiceNumber())) {
                throw new ApiException.Conflict("INVOICE_USED", "Invoice " + b.invoiceNumber() + " of " + l.getCarrierRef() + " was entered before: a carrier's invoice is paid once");
            }
            boolean open = discrepancies.existsByTenantIdAndLoadIdAndStatus(t, l.getId(), TransportDiscrepancy.Status.OPEN);
            boolean fits = LoadRules.withinTolerance(l.getAgreedCost(), b.amount(), tolerance);
            String why = !fits ? "above the agreed " + ShippingJournal.plain(l.getAgreedCost()) + " " + l.getCurrency() + " by "
                    + ShippingJournal.plain(b.amount().subtract(l.getAgreedCost())) + " (tolerance " + ShippingJournal.plain(tolerance) + " %)"
                    : open ? "fits the agreed price, but a delivery problem is not settled" : "fits the agreed price";
            FreightInvoice i = new FreightInvoice(t, l.getId(), l.getCarrierRef(), b.invoiceNumber(), b.amount(), b.currencyCode(), l.getAgreedCost(), why);
            i.setStatus(fits && !open ? FreightInvoice.Status.APPROVED : FreightInvoice.Status.TO_DECIDE);
            if (i.getStatus() == FreightInvoice.Status.APPROVED) {
                i.setDecidedBy("comparison with the agreed price");
                i.setDecidedAt(ctx.now());
            }
            i.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            invoices.saveAndFlush(i);
            changed(ctx, l, l.getStatus(), "INVOICE_ENTERED", why, "FreightInvoice" + (i.getStatus() == FreightInvoice.Status.APPROVED ? "Approved" : "Received"),
                    BusinessAudit.Operation.UPDATE, invoiceData(i));
            closeWhenDone(ctx, l);
            return l.getId();
        });
    }

    /** approve: pay it as it is. Otherwise dispute it: the carrier must send a corrected invoice with its own number. */
    public long decide(String tenant, String number, String invoiceNumber, boolean approve, String comment) {
        String c = reason(comment, approve ? "Say why this invoice is paid" : "Say what is wrong with the invoice");
        return runner.decide(tenant, Permission.DECIDE_FREIGHT_INVOICE, number, c, ctx -> {
            TransportLoad l = locked(ctx, number);
            FreightInvoice i = invoices.findByTenantIdAndLoadIdOrderById(ctx.tenantId(), l.getId()).stream().filter(x -> x.getInvoiceNumber().equals(upper(invoiceNumber)))
                    .findFirst().orElseThrow(() -> new ApiException.NotFound("Freight invoice", invoiceNumber + " of load " + number));
            if (i.getStatus() != FreightInvoice.Status.TO_DECIDE) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Invoice " + invoiceNumber + " is " + i.getStatus() + " already");
            }
            boolean involved = ctx.who().equals(i.getCreatedBy()) || tenders.findByTenantIdAndLoadIdOrderByTenderNumber(ctx.tenantId(), l.getId()).stream()
                    .anyMatch(x -> x.getStatus() == Tender.Status.ACCEPTED && (ctx.who().equals(x.getCreatedBy()) || ctx.who().equals(x.getAnsweredBy())));
            if (involved) {
                throw new ApiException.Forbidden("FOUR_EYES", "You made the deal with this carrier or entered its invoice: somebody else decides");
            }
            i.setStatus(approve ? FreightInvoice.Status.APPROVED : FreightInvoice.Status.DISPUTED);
            i.setDecidedBy(ctx.who());
            i.setDecidedAt(ctx.now());
            i.setComment(c);
            i.touch(ctx.who(), ctx.now());
            invoices.saveAndFlush(i);
            changed(ctx, l, l.getStatus(), approve ? "INVOICE_APPROVED" : "INVOICE_DISPUTED", c, approve ? "FreightInvoiceApproved" : "FreightInvoiceDisputed",
                    BusinessAudit.Operation.UPDATE, invoiceData(i));
            closeWhenDone(ctx, l);
            return l.getId();
        });
    }

    private void closeWhenDone(Ctx ctx, TransportLoad l) {
        if (l.getStatus() == Status.DELIVERED && !discrepancies.existsByTenantIdAndLoadIdAndStatus(ctx.tenantId(), l.getId(), TransportDiscrepancy.Status.OPEN)
                && invoices.findByTenantIdAndLoadIdOrderById(ctx.tenantId(), l.getId()).stream().anyMatch(i -> i.getStatus() == FreightInvoice.Status.APPROVED)) {
            l.setStatus(Status.CLOSED);
            changed(ctx, l, Status.DELIVERED, "CLOSED", null, "TransportLoadClosed", BusinessAudit.Operation.UPDATE, Map.of());
        }
    }

    // ------------------------------------------------------------------ helpers

    private TransportLoad load(String t, String number) {
        return loads.findByTenantIdAndLoadNumber(t, upper(number) == null ? "" : upper(number)).orElseThrow(() -> new ApiException.NotFound("Load", number));
    }

    private TransportLoad locked(Ctx ctx, String number) {
        return loads.lockById(loads.idOf(ctx.tenantId(), upper(number) == null ? "" : upper(number)).orElseThrow(() -> new ApiException.NotFound("Load", number)));
    }

    private static void require(TransportLoad l, String what, Status... allowed) {
        for (Status s : allowed) {
            if (l.getStatus() == s) {
                return;
            }
        }
        throw new ApiException.Conflict("INVALID_TRANSITION", "Load " + l.getLoadNumber() + " is " + l.getStatus() + ": you can " + what + " only while it is "
                + String.join(" or ", java.util.Arrays.stream(allowed).map(Enum::name).toList()));
    }

    private List<TransportShipment> live(Ctx ctx, TransportLoad l) {
        return onLoad.findByTenantIdAndLoadIdOrderById(ctx.tenantId(), l.getId()).stream().filter(x -> x.getStatus() != TransportShipment.Status.REMOVED).toList();
    }

    private List<Shipment> lockedShipments(Ctx ctx, Collection<TransportShipment> ts) {
        List<Shipment> out = new ArrayList<>();
        for (Long id : new TreeSet<>(ts.stream().map(TransportShipment::getShipmentId).toList())) {
            out.add(shipments.lockById(id));
        }
        return out;
    }

    private void move(Ctx ctx, Shipment s, Shipment.Status to, String why, String comment) {
        String before = s.getStatus().name();
        s.setStatus(to);
        s.touch(ctx.who(), ctx.now());
        shipments.saveAndFlush(s);
        journal.shipmentStatus(ctx, s, before, why, comment);
    }

    private ShipmentOrder order(Shipment s) {
        return orders.findByTenantIdAndShipmentIdOrderById(s.getTenantId(), s.getId()).stream().findFirst().orElseThrow();
    }

    private JsonNode shipTo(Shipment s) {
        return addresses.findByTenantIdAndShipmentIdOrderById(s.getTenantId(), s.getId()).stream()
                .filter(a -> "SHIP_TO".equals(a.getAddressType()) && a.getAddressSnapshot() != null).findFirst().map(a -> json.read(a.getAddressSnapshot())).orElse(null);
    }

    private Map<String, Object> shipmentData(TransportLoad l, Shipment s) {
        Map<String, Object> data = ShippingService.header(s, order(s));
        data.put("loadNumber", l.getLoadNumber());
        return data;
    }

    private void shipmentEvent(Ctx ctx, Shipment s, String type, String action, String comment, Map<String, Object> data) {
        journal.event(ctx.tenantId(), "Shipment", s.getId(), s.version(), s.getShipmentNumber(), type, BusinessAudit.Operation.UPDATE, action, s.getStatus().name(), comment, data);
    }

    /** Saves the load, keeps its history when the status moved (or something worth telling happened) and publishes one event. */
    private void changed(Ctx ctx, TransportLoad l, Status before, String why, String comment, String type, BusinessAudit.Operation op, Map<String, Object> more) {
        if (before != null) {
            l.touch(ctx.who(), ctx.now());
        }
        loads.saveAndFlush(l);
        if (before != l.getStatus() || !"LOADING_STARTED".equals(why)) {
            LoadStatusHistory h = new LoadStatusHistory(ctx.tenantId(), l.getId(), ShippingJournal.bytes(UUID.randomUUID()), before == null ? null : before.name(),
                    l.getStatus().name(), ctx.now(), why, comment == null ? null : comment.substring(0, Math.min(1000, comment.length())));
            h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            history.save(h);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("loadNumber", l.getLoadNumber());
        data.put("status", l.getStatus().name());
        data.put("facilityCode", l.getFacilityRef());
        data.put("destinationZone", l.getDestinationZone());
        data.put("carrierCode", l.getCarrierRef());
        data.put("serviceCode", l.getCarrierServiceRef());
        data.put("carrierReference", l.getCarrierReference());
        data.put("weightKg", ShippingJournal.plain(l.getWeightKg()));
        data.put("plannedPickup", str(l.getPlannedPickup()));
        data.put("plannedDelivery", str(l.getPlannedDelivery()));
        data.put("shipments", live(ctx, l).stream().map(TransportShipment::getShipmentNumber).toList());
        data.putAll(more);
        journal.event(ctx.tenantId(), "TransportLoad", l.getId(), l.version(), l.getLoadNumber(), type, op, why.toLowerCase(Locale.ROOT), l.getStatus().name(), comment, data);
    }

    private static Map<String, Object> tenderData(Tender x) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tenderNumber", x.getTenderNumber());
        m.put("offeredTo", x.getCarrierRef() + "/" + x.getCarrierServiceRef());
        m.put("price", ShippingJournal.plain(x.getOfferedCost()));
        m.put("currencyCode", x.getCurrency());
        m.put("tenderStatus", x.getStatus().name());
        m.put("reason", x.getReason());
        return m;
    }

    private static Map<String, Object> invoiceData(FreightInvoice i) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("invoiceNumber", i.getInvoiceNumber());
        m.put("invoiceStatus", i.getStatus().name());
        m.put("amount", ShippingJournal.plain(i.getAmount()));
        m.put("agreedAmount", ShippingJournal.plain(i.getAgreedAmount()));
        m.put("currencyCode", i.getCurrency());
        return m;
    }

    private static String reason(String comment, String message) {
        String c = blank(comment);
        if (c == null) {
            throw new ApiException.BusinessRule("COMMENT_REQUIRED", message);
        }
        if (c.length() > 1000) {
            throw new ApiException.BadRequest("VALIDATION_FAILED", "comment: at most 1000 characters");
        }
        return c;
    }

    private static int nz(Integer i) {
        return i == null ? 0 : i;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        return v == null || v.isNull() || v.asString("").isBlank() ? null : v.asString();
    }

    static String upper(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
