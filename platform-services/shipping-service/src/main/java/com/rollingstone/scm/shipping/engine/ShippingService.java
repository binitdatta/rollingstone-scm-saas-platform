package com.rollingstone.scm.shipping.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.shipping.change.BusinessAudit;
import com.rollingstone.scm.shipping.common.error.ApiException;
import com.rollingstone.scm.shipping.common.json.JsonSupport;
import com.rollingstone.scm.shipping.common.security.Permission;
import com.rollingstone.scm.shipping.engine.CarrierSimulator.Decision;
import com.rollingstone.scm.shipping.engine.CarrierSimulator.Parcel;
import com.rollingstone.scm.shipping.engine.ShippingRequests.CarrierBody;
import com.rollingstone.scm.shipping.engine.ShippingRequests.WeightBody;
import com.rollingstone.scm.shipping.model.GovernedEntity;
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
import com.rollingstone.scm.shipping.shipment.ShippingException;
import com.rollingstone.scm.shipping.tenant.TenantContext;

/**
 * The shipping commands, each in one transaction with its history, audit row and event:
 * <ol>
 *   <li>choose the parcel carrier service (checked with carrier-master-service: carrier and service ACTIVE, a PARCEL
 *       service) - while the shipment is OPEN;</li>
 *   <li>weigh each package (KG or LB) - while OPEN;</li>
 *   <li>book: the carrier simulator books the shipment and labels every package, or refuses (the refusal is kept with
 *       a shipping exception and answered 422 CARRIER_REFUSED) - OPEN -> BOOKED;</li>
 *   <li>void a booking (supervisor): labels voided - BOOKED -> OPEN;</li>
 *   <li>manifest: on the carrier's OPEN manifest at the facility (one is opened when there is none) - BOOKED ->
 *       MANIFESTED;</li>
 *   <li>close a manifest (supervisor): every shipment on it is confirmed shipped - MANIFESTED -> SHIPPED. That is what
 *       warehouse-outbound hears (ShipmentShipped) and passes on to order management.</li>
 * </ol>
 * Calls to carrier-master are made with no transaction open; locks are taken manifest first, then shipments, then
 * packages, in id order, everywhere.
 */
@Service
public class ShippingService {

    private final CommandRunner runner;
    private final TenantContext tenants;
    private final RemoteServices remote;
    private final CarrierSimulator carrier;
    private final Shipment.Repository shipments;
    private final ShipmentOrder.Repository orders;
    private final ShipmentLine.Repository lines;
    private final ShipmentAddress.Repository addresses;
    private final ShipmentPackage.Repository packages;
    private final CarrierBooking.Repository bookings;
    private final CarrierLabel.Repository labels;
    private final CarrierManifest.Repository manifests;
    private final ManifestPackage.Repository manifestPackages;
    private final ShipConfirmation.Repository confirmations;
    private final ShippingException.Repository exceptions;
    private final ShippingJournal journal;
    private final Numbers numbers;
    private final BodyCheck check;
    private final JsonSupport json;

    public ShippingService(CommandRunner runner, TenantContext tenants, RemoteServices remote, CarrierSimulator carrier, Shipment.Repository shipments,
                           ShipmentOrder.Repository orders, ShipmentLine.Repository lines, ShipmentAddress.Repository addresses,
                           ShipmentPackage.Repository packages, CarrierBooking.Repository bookings, CarrierLabel.Repository labels,
                           CarrierManifest.Repository manifests, ManifestPackage.Repository manifestPackages, ShipConfirmation.Repository confirmations,
                           ShippingException.Repository exceptions, ShippingJournal journal, Numbers numbers, BodyCheck check, JsonSupport json) {
        this.runner = runner;
        this.tenants = tenants;
        this.remote = remote;
        this.carrier = carrier;
        this.shipments = shipments;
        this.orders = orders;
        this.lines = lines;
        this.addresses = addresses;
        this.packages = packages;
        this.bookings = bookings;
        this.labels = labels;
        this.manifests = manifests;
        this.manifestPackages = manifestPackages;
        this.confirmations = confirmations;
        this.exceptions = exceptions;
        this.journal = journal;
        this.numbers = numbers;
        this.check = check;
        this.json = json;
    }

    // ------------------------------------------------------------------ carrier

    /** The parcel carrier service of an OPEN shipment, checked with carrier-master (422 UNKNOWN_CARRIER, CARRIER_NOT_ACTIVE ...). */
    public long chooseCarrier(String tenant, String number, CarrierBody b0) {
        CarrierBody b = b0 == null ? new CarrierBody(null, null) : new CarrierBody(upper(b0.carrierCode()), upper(b0.serviceCode()));
        check.valid(b);
        String tenantId = tenants.operate(tenant, Permission.SHIP).tenantId();
        // the shipment first: another tenant's shipment is 404 whatever carrier it names
        shipments.findByTenantIdAndShipmentNumber(tenantId, number).orElseThrow(() -> new ApiException.NotFound("Shipment", number));
        CarrierInfo info = remote.carrier(tenantId, b.carrierCode(), b.serviceCode());
        Decision problem = CarrierSimulator.serviceProblem(info, b.carrierCode(), b.serviceCode());
        if (problem != null) {
            throw new ApiException.BusinessRule(problem.reasonCode(), problem.detail());
        }
        return runner.decide(tenant, Permission.SHIP, number, b, ctx -> {
            Shipment s = locked(ctx, number);
            requireOpen(s, "choose its carrier");
            String before = s.getCarrierRef() == null ? null : s.getCarrierRef() + "/" + s.getCarrierServiceRef();
            s.setCarrierRef(b.carrierCode());
            s.setCarrierServiceRef(b.serviceCode());
            s.touch(ctx.who(), ctx.now());
            shipments.saveAndFlush(s);
            Map<String, Object> data = header(s, order(s));
            data.put("previous", before);
            journal.event(ctx.tenantId(), "Shipment", s.getId(), s.version(), number, "ShipmentCarrierChosen", BusinessAudit.Operation.UPDATE,
                    "carrier", s.getStatus().name(), null, data);
            return s.getId();
        });
    }

    // ------------------------------------------------------------------ weigh

    /** What a package of an OPEN shipment weighs (it can be weighed again until the shipment is booked). */
    public long weigh(String tenant, String number, String packageCode, WeightBody b0) {
        WeightBody b = b0 == null ? new WeightBody(null, null) : new WeightBody(b0.weight(), upper(b0.weightUom()));
        check.valid(b);
        String code = upper(packageCode);
        return runner.decide(tenant, Permission.SHIP, number, b, ctx -> {
            Shipment s = locked(ctx, number);
            requireOpen(s, "weigh its packages");
            ShipmentPackage p0 = packages.findByTenantIdAndShipmentIdAndPackageCode(ctx.tenantId(), s.getId(), code == null ? "" : code)
                    .orElseThrow(() -> new ApiException.NotFound("Package", code + " of shipment " + number));
            ShipmentPackage p = packages.lockById(p0.getId());
            p.setWeight(b.weight());
            p.setWeightUom(b.weightUom());
            p.setStatus(ShipmentPackage.Status.WEIGHED);
            p.touch(ctx.who(), ctx.now());
            packages.saveAndFlush(p);
            s.touch(ctx.who(), ctx.now());
            shipments.saveAndFlush(s);
            Map<String, Object> data = header(s, order(s));
            data.put("packageCode", p.getPackageCode());
            data.put("weight", ShippingJournal.plain(b.weight()));
            data.put("weightUom", b.weightUom());
            journal.event(ctx.tenantId(), "Shipment", s.getId(), s.version(), number, "ShipmentPackageWeighed", BusinessAudit.Operation.UPDATE,
                    "weigh", s.getStatus().name(), null, data);
            return s.getId();
        });
    }

    // ------------------------------------------------------------------ book

    /** The outcome of a booking: the shipment, and the carrier's refusal when it refused (already recorded). */
    record Booked(long shipmentId, Decision decision) {
    }

    /**
     * Book an OPEN shipment with its carrier service (carrier simulator). Needs a carrier, a ship-to address and every
     * package weighed. Booked: every package labelled with a tracking number, BOOKED. Refused: the REFUSED booking and
     * a shipping exception are kept, and the call answers 422 CARRIER_REFUSED.
     */
    public long book(String tenant, String number) {
        // what to ask carrier-master about: read first, then asked with no transaction open
        String[] target = runner.decide(tenant, Permission.SHIP, number, number, ctx -> {
            Shipment s = shipments.findByTenantIdAndShipmentNumber(ctx.tenantId(), number).orElseThrow(() -> new ApiException.NotFound("Shipment", number));
            requireBookable(ctx, s);
            return new String[] {ctx.tenantId(), s.getCarrierRef(), s.getCarrierServiceRef()};
        });
        CarrierInfo info = remote.carrier(target[0], target[1], target[2]);
        Booked r = runner.decide(tenant, Permission.SHIP, number, number, ctx -> {
            Shipment s = locked(ctx, number);
            List<ShipmentPackage> ps = requireBookable(ctx, s);
            if (!target[1].equals(s.getCarrierRef()) || !target[2].equals(s.getCarrierServiceRef())) {
                throw new ApiException.Conflict("CARRIER_CHANGED", "The carrier of " + number + " changed while booking: book again");
            }
            List<Parcel> parcels = ps.stream().map(p -> new Parcel(p.getPackageCode(), p.getWeight(), p.getWeightUom())).toList();
            Decision d = carrier.book(info, s.getCarrierRef(), s.getCarrierServiceRef(), parcels);
            CarrierBooking bk = new CarrierBooking(ctx.tenantId(), s.getId(), ShippingJournal.bytes(UUID.randomUUID()), s.getCarrierRef(),
                    s.getCarrierServiceRef());
            bk.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            ShipmentOrder so = order(s);
            if (!d.booked()) {
                bk.setStatus(CarrierBooking.Status.REFUSED);
                bk.setReasonCode(d.reasonCode());
                bk.setDetail(ShippingJournal.cut(d.detail(), 1000));
                bookings.saveAndFlush(bk);
                ShippingException x = new ShippingException(ctx.tenantId(), s.getId(), null, d.reasonCode(), ShippingJournal.cut(d.detail(), 1000));
                x.setStatus(ShippingException.Status.OPEN);
                x.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                exceptions.save(x);
                s.touch(ctx.who(), ctx.now());
                shipments.saveAndFlush(s);
                Map<String, Object> data = header(s, so);
                data.put("reasonCode", d.reasonCode());
                data.put("detail", d.detail());
                journal.event(ctx.tenantId(), "Shipment", s.getId(), s.version(), number, "ShipmentBookingRefused", BusinessAudit.Operation.UPDATE,
                        "book.refused", s.getStatus().name(), d.detail(), data);
                return new Booked(s.getId(), d);
            }
            bk.setStatus(CarrierBooking.Status.BOOKED);
            bk.setBookingReference(numbers.next("BK-" + s.getCarrierRef()));
            bk.setBookedAt(ctx.now());
            bookings.saveAndFlush(bk);
            Map<String, String> shipTo = shipTo(s);
            List<Map<String, Object>> pv = new ArrayList<>();
            int n = 0;
            for (ShipmentPackage p0 : ps) {
                ShipmentPackage p = packages.lockById(p0.getId());
                int version = labels.findFirstByTenantIdAndPackageIdOrderByLabelVersionDesc(ctx.tenantId(), p.getId())
                        .map(l -> l.getLabelVersion() + 1).orElse(1);
                String tracking = CarrierSimulator.trackingNumber(s.getCarrierRef(), p.getId(), version);
                CarrierLabel label = new CarrierLabel(ctx.tenantId(), p.getId(), ShippingJournal.bytes(UUID.randomUUID()), version);
                label.setTrackingNumber(tracking);
                label.setLabelText(CarrierSimulator.labelText(s.getCarrierRef(), s.getCarrierServiceRef(), tracking, number, p.getPackageCode(), ++n,
                        ps.size(), p.getWeight(), p.getWeightUom(), s.getFacilityRef(), shipTo));
                label.setStatus(CarrierLabel.Status.ACTIVE);
                label.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                labels.save(label);
                p.setStatus(ShipmentPackage.Status.LABELED);
                p.touch(ctx.who(), ctx.now());
                packages.saveAndFlush(p);
                pv.add(packageEntry(p, tracking));
            }
            // a booking that went through settles the refusals before it
            for (ShippingException x : exceptions.findByTenantIdAndShipmentIdAndStatus(ctx.tenantId(), s.getId(), ShippingException.Status.OPEN)) {
                x.setStatus(ShippingException.Status.RESOLVED);
                x.setResolvedAt(ctx.now());
                x.touch(ctx.who(), ctx.now());
                exceptions.save(x);
            }
            String before = s.getStatus().name();
            s.setStatus(Shipment.Status.BOOKED);
            s.touch(ctx.who(), ctx.now());
            shipments.saveAndFlush(s);
            journal.shipmentStatus(ctx, s, before, "BOOKED", null);
            Map<String, Object> data = header(s, so);
            data.put("bookingReference", bk.getBookingReference());
            data.put("packages", pv);
            journal.event(ctx.tenantId(), "Shipment", s.getId(), s.version(), number, "ShipmentBooked", BusinessAudit.Operation.UPDATE,
                    "book", s.getStatus().name(), null, data);
            return new Booked(s.getId(), d);
        });
        if (!r.decision().booked()) {
            throw new ApiException.BusinessRule("CARRIER_REFUSED", r.decision().detail() + " [" + r.decision().reasonCode() + "]");
        }
        return r.shipmentId();
    }

    /** OPEN, a carrier chosen, a ship-to address, packages, every one weighed: the packages in id order. */
    private List<ShipmentPackage> requireBookable(CommandRunner.Ctx ctx, Shipment s) {
        requireOpen(s, "book it");
        if (s.getCarrierRef() == null || s.getCarrierServiceRef() == null) {
            throw new ApiException.BusinessRule("NO_CARRIER", "Shipment " + s.getShipmentNumber() + " has no carrier service yet: choose one first");
        }
        if (addresses.findByTenantIdAndShipmentIdOrderById(ctx.tenantId(), s.getId()).stream().noneMatch(a -> "SHIP_TO".equals(a.getAddressType()))) {
            throw new ApiException.BusinessRule("NO_SHIP_TO", "Shipment " + s.getShipmentNumber() + " has no ship-to address: a carrier cannot book it");
        }
        List<ShipmentPackage> ps = packages.findByTenantIdAndShipmentIdOrderById(ctx.tenantId(), s.getId());
        if (ps.isEmpty()) {
            throw new ApiException.BusinessRule("NO_PACKAGES", "Shipment " + s.getShipmentNumber() + " has no packages");
        }
        List<String> unweighed = ps.stream().filter(p -> p.getWeight() == null).map(ShipmentPackage::getPackageCode).toList();
        if (!unweighed.isEmpty()) {
            throw new ApiException.BusinessRule("PACKAGE_NOT_WEIGHED", "Weigh every package first; not weighed: " + String.join(", ", unweighed));
        }
        return ps;
    }

    // ------------------------------------------------------------------ void

    /** A supervisor takes a BOOKED shipment back to OPEN: the booking VOIDED, its labels VOID, packages WEIGHED again. */
    public long voidBooking(String tenant, String number, String comment) {
        String c = blank(comment);
        return runner.decide(tenant, Permission.SUPERVISE, number, c, ctx -> {
            Shipment s = locked(ctx, number);
            requireParcel(s);
            if (s.getStatus() != Shipment.Status.BOOKED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Shipment " + number + " is " + s.getStatus() + ": only a BOOKED shipment's booking is voided"
                        + (s.getStatus() == Shipment.Status.MANIFESTED ? " (it is on a manifest already)" : ""));
            }
            CarrierBooking bk = bookings.findFirstByTenantIdAndShipmentIdAndStatusOrderByIdDesc(ctx.tenantId(), s.getId(), CarrierBooking.Status.BOOKED)
                    .orElseThrow();
            bk.setStatus(CarrierBooking.Status.VOIDED);
            bk.touch(ctx.who(), ctx.now());
            bookings.save(bk);
            List<ShipmentPackage> ps = packages.findByTenantIdAndShipmentIdOrderById(ctx.tenantId(), s.getId());
            for (CarrierLabel l : labels.findByTenantIdAndPackageIdInOrderById(ctx.tenantId(), ps.stream().map(ShipmentPackage::getId).toList())) {
                if (l.getStatus() == CarrierLabel.Status.ACTIVE) {
                    l.setStatus(CarrierLabel.Status.VOID);
                    l.touch(ctx.who(), ctx.now());
                    labels.save(l);
                }
            }
            for (ShipmentPackage p0 : ps) {
                ShipmentPackage p = packages.lockById(p0.getId());
                p.setStatus(ShipmentPackage.Status.WEIGHED);
                p.touch(ctx.who(), ctx.now());
                packages.save(p);
            }
            String before = s.getStatus().name();
            s.setStatus(Shipment.Status.OPEN);
            s.touch(ctx.who(), ctx.now());
            shipments.saveAndFlush(s);
            journal.shipmentStatus(ctx, s, before, "BOOKING_VOIDED", c);
            Map<String, Object> data = header(s, order(s));
            data.put("bookingReference", bk.getBookingReference());
            journal.event(ctx.tenantId(), "Shipment", s.getId(), s.version(), number, "ShipmentBookingVoided", BusinessAudit.Operation.UPDATE,
                    "void", s.getStatus().name(), c, data);
            return s.getId();
        });
    }

    // ------------------------------------------------------------------ manifest

    /** Put a BOOKED shipment's packages on its carrier's OPEN manifest at the facility (opened when there is none). */
    public long manifest(String tenant, String number) {
        for (int again = 5; ; again--) {
            try {
                return putOnManifest(tenant, number);
            } catch (DataIntegrityViolationException sameMoment) {
                // somebody opened this carrier's manifest at the same moment: this shipment joins that one
                if (again == 0) {
                    throw sameMoment;
                }
            }
        }
    }

    private long putOnManifest(String tenant, String number) {
        return runner.decide(tenant, Permission.SHIP, number, number, ctx -> {
            Shipment s0 = shipments.findByTenantIdAndShipmentNumber(ctx.tenantId(), number).orElseThrow(() -> new ApiException.NotFound("Shipment", number));
            requireParcel(s0);
            if (s0.getStatus() != Shipment.Status.BOOKED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Shipment " + number + " is " + s0.getStatus()
                        + ": only a BOOKED shipment goes on a manifest" + (s0.getStatus() == Shipment.Status.OPEN ? " (book it first)" : ""));
            }
            // the manifest first (closing a manifest locks it before its shipments), then the shipment
            CarrierManifest m = openManifest(ctx, s0.getFacilityRef(), s0.getCarrierRef());
            Shipment s = shipments.lockById(s0.getId());
            requireParcel(s);
            if (s.getStatus() != Shipment.Status.BOOKED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Shipment " + number + " is " + s.getStatus() + " now: only a BOOKED shipment goes on a manifest");
            }
            List<String> codes = new ArrayList<>();
            for (ShipmentPackage p0 : packages.findByTenantIdAndShipmentIdOrderById(ctx.tenantId(), s.getId())) {
                ShipmentPackage p = packages.lockById(p0.getId());
                ManifestPackage mp = new ManifestPackage(ctx.tenantId(), m.getId(), p.getId());
                mp.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                manifestPackages.save(mp);
                p.setStatus(ShipmentPackage.Status.MANIFESTED);
                p.touch(ctx.who(), ctx.now());
                packages.save(p);
                codes.add(p.getPackageCode());
            }
            m.touch(ctx.who(), ctx.now());
            manifests.saveAndFlush(m);
            String before = s.getStatus().name();
            s.setStatus(Shipment.Status.MANIFESTED);
            s.touch(ctx.who(), ctx.now());
            shipments.saveAndFlush(s);
            journal.shipmentStatus(ctx, s, before, "MANIFESTED", m.getManifestNumber());
            Map<String, Object> data = header(s, order(s));
            data.put("manifestNumber", m.getManifestNumber());
            data.put("packages", codes);
            journal.event(ctx.tenantId(), "Shipment", s.getId(), s.version(), number, "ShipmentManifested", BusinessAudit.Operation.UPDATE,
                    "manifest", s.getStatus().name(), null, data);
            return s.getId();
        });
    }

    /** The OPEN manifest of a carrier at a facility, locked; a new one when there is none. */
    private CarrierManifest openManifest(CommandRunner.Ctx ctx, String facility, String carrierCode) {
        for (Long id : manifests.openIds(ctx.tenantId(), facility, carrierCode)) {
            CarrierManifest m = manifests.lockById(id);
            if (m.getStatus() == CarrierManifest.Status.OPEN) {
                return m;
            }
        }
        // the database allows one OPEN manifest per facility and carrier: a manifest opened at the same moment by
        // someone else makes this insert fail, and manifest() tries again and finds that one
        CarrierManifest m = new CarrierManifest(ctx.tenantId(), facility, carrierCode, numbers.next("MF-" + carrierCode));
        m.setStatus(CarrierManifest.Status.OPEN);
        m.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        manifests.saveAndFlush(m);
        Map<String, Object> data = manifestHeader(m);
        journal.event(ctx.tenantId(), "CarrierManifest", m.getId(), m.version(), m.getManifestNumber(), "CarrierManifestOpened",
                BusinessAudit.Operation.CREATE, "manifest.open", m.getStatus().name(), null, data);
        return manifests.lockById(m.getId());
    }

    /**
     * A supervisor closes an OPEN manifest (the carrier collected it): CLOSED, and every shipment on it is confirmed
     * shipped - everything planned left, packages SHIPPED, one ship confirmation each, ShipmentShipped.
     */
    public long closeManifest(String tenant, String manifestNumber, String comment) {
        String c = blank(comment);
        String number = upper(manifestNumber);
        return runner.decide(tenant, Permission.SUPERVISE, number, c, ctx -> {
            CarrierManifest m0 = manifests.findByTenantIdAndManifestNumber(ctx.tenantId(), number == null ? "" : number)
                    .orElseThrow(() -> new ApiException.NotFound("Manifest", number));
            CarrierManifest m = manifests.lockById(m0.getId());
            if (m.getStatus() != CarrierManifest.Status.OPEN) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Manifest " + number + " is " + m.getStatus() + ": only an OPEN manifest is closed");
            }
            List<ManifestPackage> mps = manifestPackages.findByTenantIdAndManifestIdOrderById(ctx.tenantId(), m.getId());
            if (mps.isEmpty()) {
                throw new ApiException.Conflict("MANIFEST_EMPTY", "Manifest " + number + " holds no packages: nothing for the carrier to collect");
            }
            TreeSet<Long> shipmentIds = new TreeSet<>();
            for (ManifestPackage mp : mps) {
                packages.findById(mp.getPackageId()).ifPresent(p -> shipmentIds.add(p.getShipmentId()));
            }
            m.setStatus(CarrierManifest.Status.CLOSED);
            m.setClosedAt(ctx.now());
            m.touch(ctx.who(), ctx.now());
            manifests.saveAndFlush(m);
            List<String> shipped = new ArrayList<>();
            for (Long id : shipmentIds) {
                Shipment s = shipments.lockById(id);
                ship(ctx, s, m, c);
                shipped.add(s.getShipmentNumber());
            }
            Map<String, Object> data = manifestHeader(m);
            data.put("shipments", shipped);
            data.put("packages", mps.size());
            journal.event(ctx.tenantId(), "CarrierManifest", m.getId(), m.version(), m.getManifestNumber(), "CarrierManifestClosed",
                    BusinessAudit.Operation.UPDATE, "manifest.close", m.getStatus().name(), c, data);
            return m.getId();
        });
    }

    /** One shipment of a closing manifest leaves: lines shipped in full, packages SHIPPED, a ship confirmation, SHIPPED. */
    private void ship(CommandRunner.Ctx ctx, Shipment s, CarrierManifest m, String comment) {
        leaves(ctx, s, Shipment.Status.MANIFESTED, "MANIFEST_CLOSED", comment, Map.of("manifestNumber", m.getManifestNumber()), null);
    }

    /**
     * A locked shipment leaves the building, with a parcel manifest or on a truck ({@code how} says which): lines shipped in full,
     * packages SHIPPED, a ship confirmation, SHIPPED, ShipmentShipped. {@code freightReference}: the trucker's reference, used as the
     * tracking number of every package; null for parcels, which have their own.
     */
    public void leaves(CommandRunner.Ctx ctx, Shipment s, Shipment.Status from, String reason, String comment, Map<String, Object> how, String freightReference) {
        if (s.getStatus() != from) {
            throw new IllegalStateException("Shipment " + s.getShipmentNumber() + " of " + how + " is " + s.getStatus() + ", not " + from);
        }
        ShipConfirmation sc = new ShipConfirmation(ctx.tenantId(), s.getId(), ShippingJournal.bytes(UUID.randomUUID()), "COMMITTED", ctx.now(), ctx.now());
        sc.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        confirmations.saveAndFlush(sc);
        ShipmentOrder so = order(s);
        List<Map<String, Object>> lv = new ArrayList<>();
        for (ShipmentLine l : lines.findByTenantIdAndOrderIdInOrderById(ctx.tenantId(), List.of(so.getId()))) {
            BigDecimal q = l.getPlannedQty().subtract(l.getShippedQty());
            l.setShippedQty(l.getPlannedQty());
            l.touch(ctx.who(), ctx.now());
            lines.save(l);
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("outboundLineId", l.getOutboundLineRef());
            x.put("lineNumber", l.getOrderLineNumber());
            x.put("itemCode", l.getItemRef());
            x.put("quantity", ShippingJournal.plain(q));
            x.put("uom", l.getUom());
            lv.add(x);
        }
        List<Map<String, Object>> pv = new ArrayList<>();
        List<ShipmentPackage> ps = packages.findByTenantIdAndShipmentIdOrderById(ctx.tenantId(), s.getId());
        Map<Long, String> tracking = activeTracking(ctx, ps);
        for (ShipmentPackage p0 : ps) {
            ShipmentPackage p = packages.lockById(p0.getId());
            p.setStatus(ShipmentPackage.Status.SHIPPED);
            p.touch(ctx.who(), ctx.now());
            packages.save(p);
            pv.add(packageEntry(p, freightReference != null ? freightReference : tracking.get(p.getId())));
        }
        String before = s.getStatus().name();
        s.setStatus(Shipment.Status.SHIPPED);
        s.setShippedAt(ctx.now());
        s.touch(ctx.who(), ctx.now());
        shipments.saveAndFlush(s);
        journal.shipmentStatus(ctx, s, before, reason, comment);
        Map<String, Object> data = header(s, so);
        data.putAll(how);
        data.put("confirmationId", ShippingJournal.uuid(sc.getConfirmationUuid()).toString());
        data.put("shippedAt", ctx.now().toString());
        if (freightReference != null) {
            data.put("bookingReference", freightReference);
        } else {
            bookings.findFirstByTenantIdAndShipmentIdAndStatusOrderByIdDesc(ctx.tenantId(), s.getId(), CarrierBooking.Status.BOOKED)
                    .ifPresent(b -> data.put("bookingReference", b.getBookingReference()));
        }
        data.put("trackingNumber", pv.isEmpty() ? null : pv.get(0).get("trackingNumber"));
        data.put("packages", pv);
        data.put("lines", lv);
        journal.event(ctx.tenantId(), "Shipment", s.getId(), s.version(), s.getShipmentNumber(), "ShipmentShipped", BusinessAudit.Operation.UPDATE,
                "ship", s.getStatus().name(), comment, data);
    }

    // ------------------------------------------------------------------ exceptions

    /** A supervisor marks an OPEN shipping exception RESOLVED (what was done goes in the comment). */
    public long resolveException(String tenant, String number, long exceptionId, String comment) {
        String c = blank(comment);
        return runner.decide(tenant, Permission.SUPERVISE, number, c, ctx -> {
            Shipment s = locked(ctx, number);
            ShippingException x = exceptions.findByTenantIdAndShipmentIdOrderById(ctx.tenantId(), s.getId()).stream()
                    .filter(e -> e.getId() == exceptionId).findFirst()
                    .orElseThrow(() -> new ApiException.NotFound("Shipping exception", exceptionId + " of shipment " + number));
            if (x.getStatus() != ShippingException.Status.OPEN) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Shipping exception " + exceptionId + " is " + x.getStatus() + " already");
            }
            x.setStatus(ShippingException.Status.RESOLVED);
            x.setResolvedAt(ctx.now());
            x.touch(ctx.who(), ctx.now());
            exceptions.saveAndFlush(x);
            s.touch(ctx.who(), ctx.now());
            shipments.saveAndFlush(s);
            Map<String, Object> data = header(s, order(s));
            data.put("exceptionId", x.getId());
            data.put("reasonCode", x.getReasonCode());
            journal.event(ctx.tenantId(), "Shipment", s.getId(), s.version(), number, "ShippingExceptionResolved", BusinessAudit.Operation.UPDATE,
                    "exception.resolve", s.getStatus().name(), c, data);
            return s.getId();
        });
    }

    // ------------------------------------------------------------------ helpers

    private Shipment locked(CommandRunner.Ctx ctx, String number) {
        Shipment s = shipments.findByTenantIdAndShipmentNumber(ctx.tenantId(), number == null ? "" : number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Shipment", number));
        return shipments.lockById(s.getId());
    }

    /** A shipment on a truck load follows the load: the parcel steps leave it alone. */
    private static void requireParcel(Shipment s) {
        if ("FREIGHT".equals(s.getMode())) {
            throw new ApiException.Conflict("ON_A_LOAD", "Shipment " + s.getShipmentNumber() + " goes by truck: work on its load, or take it off the load first");
        }
    }

    private static void requireOpen(Shipment s, String what) {
        requireParcel(s);
        if (s.getStatus() != Shipment.Status.OPEN) {
            throw new ApiException.Conflict("INVALID_TRANSITION", "Shipment " + s.getShipmentNumber() + " is " + s.getStatus() + ": you can " + what
                    + " only while it is OPEN" + (s.getStatus() == Shipment.Status.BOOKED ? " (a supervisor can void the booking)" : ""));
        }
    }

    private ShipmentOrder order(Shipment s) {
        return orders.findByTenantIdAndShipmentIdOrderById(s.getTenantId(), s.getId()).stream().findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> shipTo(Shipment s) {
        return addresses.findByTenantIdAndShipmentIdOrderById(s.getTenantId(), s.getId()).stream()
                .filter(a -> "SHIP_TO".equals(a.getAddressType()) && a.getAddressSnapshot() != null).findFirst()
                .map(a -> {
                    JsonNode n = json.read(a.getAddressSnapshot());
                    Map<String, String> m = new LinkedHashMap<>();
                    n.properties().forEach(e -> m.put(e.getKey(), e.getValue().isNull() ? null : e.getValue().asString()));
                    return m;
                }).orElse(null);
    }

    private Map<Long, String> activeTracking(CommandRunner.Ctx ctx, List<ShipmentPackage> ps) {
        Map<Long, String> m = new LinkedHashMap<>();
        labels.findByTenantIdAndPackageIdInOrderById(ctx.tenantId(), ps.stream().map(ShipmentPackage::getId).toList()).stream()
                .filter(l -> l.getStatus() == CarrierLabel.Status.ACTIVE)
                .sorted(Comparator.comparing(CarrierLabel::getLabelVersion))
                .forEach(l -> m.put(l.getPackageId(), l.getTrackingNumber()));
        return m;
    }

    /** Who and what an event is about: the shipment, its carrier service and the outbound order it carries. */
    public static Map<String, Object> header(Shipment s, ShipmentOrder so) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("shipmentNumber", s.getShipmentNumber());
        data.put("status", s.getStatus().name());
        data.put("facilityCode", s.getFacilityRef());
        data.put("carrierCode", s.getCarrierRef());
        data.put("serviceCode", s.getCarrierServiceRef());
        data.put("outboundId", so.getOutboundOrderRef());
        data.put("outboundNumber", so.getOutboundNumber());
        data.put("orderNumber", so.getOrderNumber());
        data.put("fulfillmentNumber", so.getFulfillmentNumber());
        return data;
    }

    static Map<String, Object> manifestHeader(CarrierManifest m) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("manifestNumber", m.getManifestNumber());
        data.put("facilityCode", m.getFacilityRef());
        data.put("carrierCode", m.getCarrierRef());
        data.put("status", m.getStatus().name());
        return data;
    }

    private static Map<String, Object> packageEntry(ShipmentPackage p, String tracking) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("packageCode", p.getPackageCode());
        m.put("trackingNumber", tracking);
        m.put("weight", ShippingJournal.plain(p.getWeight()));
        m.put("weightUom", p.getWeightUom());
        return m;
    }

    static String upper(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
