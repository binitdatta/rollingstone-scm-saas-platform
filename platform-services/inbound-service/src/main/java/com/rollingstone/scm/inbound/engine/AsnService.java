package com.rollingstone.scm.inbound.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.inbound.asn.AsnCancellation;
import com.rollingstone.scm.inbound.asn.AsnHandlingUnit;
import com.rollingstone.scm.inbound.asn.AsnHeader;
import com.rollingstone.scm.inbound.asn.AsnHuContent;
import com.rollingstone.scm.inbound.asn.AsnLine;
import com.rollingstone.scm.inbound.asn.AsnOrder;
import com.rollingstone.scm.inbound.change.BusinessAudit;
import com.rollingstone.scm.inbound.common.error.ApiException;
import com.rollingstone.scm.inbound.common.security.Permission;
import com.rollingstone.scm.inbound.common.web.ETags;
import com.rollingstone.scm.inbound.engine.InboundRequests.AsnBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.AsnLineBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.PackContent;
import com.rollingstone.scm.inbound.engine.InboundRequests.PackageBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.ReasonBody;
import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.receiving.InboundOrder;
import com.rollingstone.scm.inbound.remote.RemoteServices;
import com.rollingstone.scm.inbound.tenant.TenantContext;

/**
 * Advance shipping notices. An ASN is checked against the live purchase orders before it is stored: every order must
 * be receivable and from the ASN's supplier (and site), every line must ship an open order line in its unit, to the
 * ASN's facility, no more than the delivery's open quantity plus the order's over-receipt tolerance.
 *
 * <p>ANNOUNCED (changeable; each change is a new revision) -> ARRIVED (checked in at the dock) -> RECEIVING (first
 * receipt) -> RECEIVED (everything shipped arrived) or CLOSED (closed short). CANCELLED only before anything is
 * received and while no inbound order is open for it.
 */
@Service
public class AsnService {

    static final Set<String> MODES = Set.of("TRUCK", "LTL", "PARCEL", "OCEAN", "AIR", "RAIL");

    private final CommandRunner runner;
    private final TenantContext tenants;
    private final RemoteServices remote;
    private final InboundJournal journal;
    private final AsnHeader.Repository asns;
    private final AsnOrder.Repository asnOrders;
    private final AsnLine.Repository asnLines;
    private final AsnHandlingUnit.Repository units;
    private final AsnHuContent.Repository contents;
    private final AsnCancellation.Repository cancellations;
    private final InboundOrder.Repository orders;

    public AsnService(CommandRunner runner, TenantContext tenants, RemoteServices remote, InboundJournal journal, AsnHeader.Repository asns,
                      AsnOrder.Repository asnOrders, AsnLine.Repository asnLines, AsnHandlingUnit.Repository units,
                      AsnHuContent.Repository contents, AsnCancellation.Repository cancellations, InboundOrder.Repository orders) {
        this.runner = runner;
        this.tenants = tenants;
        this.remote = remote;
        this.journal = journal;
        this.asns = asns;
        this.asnOrders = asnOrders;
        this.asnLines = asnLines;
        this.units = units;
        this.contents = contents;
        this.cancellations = cancellations;
        this.orders = orders;
    }

    /** A line of the ASN resolved against its purchase order. */
    record Resolved(AsnLineBody body, PoSnapshot po, PoSnapshot.Line line, PoSnapshot.Schedule schedule, String uom) {
    }

    record Plan(Map<String, PoSnapshot> orders, List<Resolved> lines, String siteCode) {
    }

    public CommandRunner.Result create(String tenant, AsnBody b, String key, String source) {
        String tenantId = tenants.operate(tenant, Permission.ASN).tenantId();
        Plan plan = check(tenantId, b);
        return runner.run(tenant, Permission.ASN, "asn.create", key, source, b.asnNumber(), b, ctx -> {
            if (asns.existsByTenantIdAndAsnNumber(ctx.tenantId(), b.asnNumber())) {
                throw new ApiException.Conflict("ASN_NUMBER_EXISTS", "ASN " + b.asnNumber() + " already exists in this tenant");
            }
            AsnHeader a = new AsnHeader(ctx.tenantId(), b.asnNumber());
            a.setStatus(AsnHeader.Status.ANNOUNCED);
            a.setRevision(1);
            header(a, b, plan);
            a.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            asns.saveAndFlush(a);
            store(ctx, a, b, plan);
            journal.asnStatus(ctx, a, null, "CREATED");
            journal.event(ctx.tenantId(), "Asn", a.getId(), a.version(), a.getAsnNumber(), "AsnAnnounced", BusinessAudit.Operation.CREATE,
                    "asn.announce", a.getStatus().name(), null, data(a, plan));
            return a.getId();
        });
    }

    /** Replaces the ASN's content (lines and packages) while it is ANNOUNCED; revision + 1. If-Match. */
    public long update(String tenant, String number, AsnBody b, String ifMatch) {
        long expected = ETags.requireVersion(ifMatch);
        String tenantId = tenants.operate(tenant, Permission.ASN).tenantId();
        Plan plan = check(tenantId, b);
        return runner.decide(tenant, Permission.ASN, number, b, ctx -> {
            AsnHeader a = lock(ctx.tenantId(), number);
            ETags.check("ASN " + number, expected, a.version());
            if (!a.getAsnNumber().equals(b.asnNumber())) {
                throw new ApiException.BusinessRule("ASN_NUMBER_IMMUTABLE", "asnNumber cannot change (it is " + a.getAsnNumber() + ")");
            }
            if (a.getStatus() != AsnHeader.Status.ANNOUNCED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "ASN " + number + " is " + a.getStatus() + "; only an ANNOUNCED ASN can change");
            }
            if (orders.existsByTenantIdAndSourceTypeAndSourceRefAndStatusNot(ctx.tenantId(), InboundOrder.SourceType.ASN, a.getId(),
                    InboundOrder.Status.CANCELLED)) {
                throw new ApiException.Conflict("ASN_HAS_INBOUND_ORDER", "An inbound order was built from ASN " + number
                        + "; cancel it before changing the ASN");
            }
            contents.deleteAll(contents.findByTenantIdAndAsnId(ctx.tenantId(), a.getId()));
            units.deleteAll(units.findByTenantIdAndAsnIdOrderById(ctx.tenantId(), a.getId()));
            asnLines.deleteAll(asnLines.findByTenantIdAndAsnIdOrderByLineNumber(ctx.tenantId(), a.getId()));
            asnOrders.deleteAll(asnOrders.findByTenantIdAndAsnIdOrderById(ctx.tenantId(), a.getId()));
            asnOrders.flush();
            header(a, b, plan);
            a.setRevision(a.getRevision() + 1);
            a.touch(ctx.who(), ctx.now());
            asns.saveAndFlush(a);
            store(ctx, a, b, plan);
            journal.event(ctx.tenantId(), "Asn", a.getId(), a.version(), number, "AsnRevised", BusinessAudit.Operation.UPDATE,
                    "asn.revise", a.getStatus().name(), null, data(a, plan));
            return a.getId();
        });
    }

    /** The truck is at the dock: ANNOUNCED -> ARRIVED. */
    public long arrive(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.RECEIVE, number, comment, ctx -> {
            AsnHeader a = lock(ctx.tenantId(), number);
            if (a.getStatus() != AsnHeader.Status.ANNOUNCED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "ASN " + number + " is " + a.getStatus() + "; only an ANNOUNCED ASN arrives");
            }
            return transition(ctx, a, AsnHeader.Status.ARRIVED, "ARRIVED", "AsnArrived", comment);
        });
    }

    /** Cancel before anything was received (ANNOUNCED or ARRIVED) and while no inbound order is open for it. */
    public long cancel(String tenant, String number, ReasonBody r) {
        return runner.decide(tenant, Permission.ASN, number, r, ctx -> {
            AsnHeader a = lock(ctx.tenantId(), number);
            if (a.getStatus() != AsnHeader.Status.ANNOUNCED && a.getStatus() != AsnHeader.Status.ARRIVED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "ASN " + number + " is " + a.getStatus()
                        + "; only an ASN with nothing received can be cancelled");
            }
            if (orders.existsByTenantIdAndSourceTypeAndSourceRefAndStatusNot(ctx.tenantId(), InboundOrder.SourceType.ASN, a.getId(),
                    InboundOrder.Status.CANCELLED)) {
                throw new ApiException.Conflict("ASN_HAS_INBOUND_ORDER", "Cancel the inbound order built from ASN " + number + " first");
            }
            AsnCancellation c = new AsnCancellation(ctx.tenantId(), a.getId(), a.getRevision(), r.reasonCode(), ctx.now(), "ACCEPTED");
            c.setDecidedAt(ctx.now());
            c.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            cancellations.save(c);
            return transition(ctx, a, AsnHeader.Status.CANCELLED, r.reasonCode(), "AsnCancelled", r.comment());
        });
    }

    /** Called by receiving when an inbound order built from the ASN closes: RECEIVING / ARRIVED / ANNOUNCED -> CLOSED. */
    void closeFromOrder(CommandRunner.Ctx ctx, long asnId, String reason, String comment) {
        AsnHeader a = asns.lockById(asnId);
        if (a.getStatus() == AsnHeader.Status.CLOSED || a.getStatus() == AsnHeader.Status.CANCELLED) {
            return;
        }
        transition(ctx, a, AsnHeader.Status.CLOSED, reason, "AsnClosed", comment);
    }

    long transition(CommandRunner.Ctx ctx, AsnHeader a, AsnHeader.Status to, String reason, String event, String comment) {
        String from = a.getStatus().name();
        a.setStatus(to);
        a.touch(ctx.who(), ctx.now());
        asns.saveAndFlush(a);
        journal.asnStatus(ctx, a, from, reason);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("asnNumber", a.getAsnNumber());
        d.put("supplierCode", a.getSupplierRef());
        d.put("facilityCode", a.getDestinationFacilityRef());
        d.put("from", from);
        d.put("reason", reason);
        journal.event(ctx.tenantId(), "Asn", a.getId(), a.version(), a.getAsnNumber(), event, BusinessAudit.Operation.UPDATE,
                "asn." + to.name().toLowerCase(), to.name(), comment, d);
        return a.getId();
    }

    AsnHeader lock(String tenantId, String number) {
        AsnHeader a = asns.findByTenantIdAndAsnNumber(tenantId, number).orElseThrow(() -> new ApiException.NotFound("ASN", number));
        return asns.lockById(a.getId());
    }

    // ------------------------------------------------------------------ checks

    /** Everything that needs another service, before the transaction: facility, orders, lines, quantities, packages. */
    Plan check(String tenantId, AsnBody b) {
        if (!MODES.contains(b.transportMode())) {
            throw new ApiException.BusinessRule("UNKNOWN_TRANSPORT_MODE", "transportMode must be one of " + MODES);
        }
        if (b.shippedAt() != null && b.expectedArrival() != null && b.expectedArrival().isBefore(b.shippedAt())) {
            throw new ApiException.BusinessRule("ARRIVAL_BEFORE_SHIPMENT", "expectedArrival cannot be before shippedAt");
        }
        remote.requireFacility(tenantId, b.facilityCode(), "facilityCode");
        Map<String, PoSnapshot> pos = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < b.lines().size(); i++) {
            String n = b.lines().get(i).poNumber();
            if (!pos.containsKey(n)) {
                if (pos.size() == 20) {
                    throw new ApiException.BusinessRule("TOO_MANY_ORDERS", "An ASN ships against at most 20 purchase orders");
                }
                PoSnapshot po = PoSnapshot.of(remote.purchaseOrder(tenantId, n, "lines[" + i + "].poNumber"));
                po.requireReceivable("lines[" + i + "].poNumber");
                if (!b.supplierCode().equals(po.supplierCode())) {
                    problems.add("lines[" + i + "]: purchase order " + n + " is from supplier " + po.supplierCode() + ", not " + b.supplierCode());
                }
                if (b.supplierSiteCode() != null && !b.supplierSiteCode().equals(po.supplierSiteCode())) {
                    problems.add("lines[" + i + "]: purchase order " + n + " is with site " + po.supplierSiteCode() + ", not " + b.supplierSiteCode());
                }
                pos.put(n, po);
            }
        }
        if (!problems.isEmpty()) {
            throw new ApiException.BusinessRule("SUPPLIER_MISMATCH", String.join("; ", problems));
        }
        List<Resolved> lines = new ArrayList<>();
        Map<String, BigDecimal> perSchedule = new HashMap<>();
        for (int i = 0; i < b.lines().size(); i++) {
            AsnLineBody l = b.lines().get(i);
            String field = "lines[" + i + "]";
            PoSnapshot po = pos.get(l.poNumber());
            PoSnapshot.Line pl = po.line(l.poLineNumber(), field);
            PoSnapshot.Schedule s = pl.schedule(l.scheduleNumber(), b.facilityCode(), field);
            if (!s.open()) {
                throw new ApiException.BusinessRule("SCHEDULE_NOT_OPEN", field + ": delivery " + s.number() + " of line " + pl.number() + " is " + s.status());
            }
            String uom = l.uomCode() == null ? pl.uomCode() : l.uomCode();
            if (!uom.equals(pl.uomCode())) {
                throw new ApiException.BusinessRule("ASN_UNIT_MISMATCH", field + ": line " + pl.number() + " of " + po.number() + " is ordered in "
                        + pl.uomCode() + ", not " + uom);
            }
            String k = po.number() + "/" + pl.number() + "/" + s.number();
            BigDecimal total = perSchedule.merge(k, l.quantity(), BigDecimal::add);
            if (total.compareTo(pl.maxQty(s.openQty())) > 0) {
                throw new ApiException.BusinessRule("ASN_QUANTITY_EXCEEDS_OPEN", field + ": " + total.stripTrailingZeros().toPlainString() + " " + uom
                        + " shipped against " + k + ", but only " + s.openQty().stripTrailingZeros().toPlainString() + " is open (tolerance "
                        + pl.overReceiptPct().stripTrailingZeros().toPlainString() + "%)");
            }
            lines.add(new Resolved(l, po, pl, s, uom));
        }
        checkPackages(tenantId, b);
        String site = b.supplierSiteCode() != null ? b.supplierSiteCode() : pos.values().iterator().next().supplierSiteCode();
        return new Plan(pos, lines, site);
    }

    private void checkPackages(String tenantId, AsnBody b) {
        if (b.packages() == null) {
            return;
        }
        Set<String> codes = new HashSet<>();
        Set<String> ssccs = new HashSet<>();
        BigDecimal[] packed = new BigDecimal[b.lines().size()];
        for (int i = 0; i < b.packages().size(); i++) {
            PackageBody p = b.packages().get(i);
            String field = "packages[" + i + "]";
            if (!codes.add(p.packageCode())) {
                throw new ApiException.BusinessRule("DUPLICATE_PACKAGE", field + ": package " + p.packageCode() + " appears twice");
            }
            if (p.sscc() != null && (!ssccs.add(p.sscc()) || units.existsByTenantIdAndSscc(tenantId, p.sscc()))) {
                throw new ApiException.Conflict("SSCC_EXISTS", field + ": SSCC " + p.sscc() + " is already used");
            }
            for (PackContent c : p.contents() == null ? List.<PackContent>of() : p.contents()) {
                if (c.lineNumber() > b.lines().size()) {
                    throw new ApiException.BusinessRule("UNKNOWN_ASN_LINE", field + ": the ASN has no line " + c.lineNumber());
                }
                int li = c.lineNumber() - 1;
                packed[li] = (packed[li] == null ? BigDecimal.ZERO : packed[li]).add(c.quantity());
                if (packed[li].compareTo(b.lines().get(li).quantity()) > 0) {
                    throw new ApiException.BusinessRule("PACKED_MORE_THAN_SHIPPED", field + ": more of line " + c.lineNumber() + " is packed than shipped");
                }
            }
        }
        for (int i = 0; i < b.packages().size(); i++) {
            PackageBody p = b.packages().get(i);
            if (p.parentPackageCode() != null && (!codes.contains(p.parentPackageCode()) || p.parentPackageCode().equals(p.packageCode()))) {
                throw new ApiException.BusinessRule("UNKNOWN_PARENT_PACKAGE", "packages[" + i + "]: parent " + p.parentPackageCode() + " is not another package of this ASN");
            }
        }
    }

    private static void header(AsnHeader a, AsnBody b, Plan plan) {
        a.setSupplierRef(b.supplierCode());
        a.setSupplierSiteRef(plan.siteCode());
        a.setDestinationFacilityRef(b.facilityCode());
        a.setCarrierRef(b.carrierCode());
        a.setShipmentReference(b.shipmentReference());
        a.setTransportMode(b.transportMode());
        a.setShippedAt(b.shippedAt());
        a.setExpectedArrival(b.expectedArrival());
    }

    private void store(CommandRunner.Ctx ctx, AsnHeader a, AsnBody b, Plan plan) {
        String t = ctx.tenantId();
        Map<String, Long> orderIds = new HashMap<>();
        for (PoSnapshot po : plan.orders().values()) {
            AsnOrder o = new AsnOrder(t, a.getId(), po.id(), po.number(), po.revision());
            o.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            orderIds.put(po.number(), asnOrders.save(o).getId());
        }
        List<Long> lineIds = new ArrayList<>();
        int n = 1;
        for (Resolved r : plan.lines()) {
            AsnLine l = new AsnLine(t, a.getId(), n++);
            l.setAsnOrderId(orderIds.get(r.po().number()));
            l.setPoLineRef((long) r.line().number());
            l.setPoScheduleRef((long) r.schedule().number());
            l.setItemRef(r.line().itemCode());
            l.setShippedQty(r.body().quantity());
            l.setUomCode(r.uom());
            l.setLotCode(r.body().lotCode());
            l.setExpiryDate(r.body().expiryDate());
            l.setOriginCountry(r.body().originCountry());
            l.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            lineIds.add(asnLines.save(l).getId());
        }
        if (b.packages() == null) {
            return;
        }
        Map<String, AsnHandlingUnit> byCode = new LinkedHashMap<>();
        for (PackageBody p : b.packages()) {
            AsnHandlingUnit u = new AsnHandlingUnit(t, a.getId(), p.packageCode());
            u.setSscc(p.sscc());
            u.setPackageType(p.packageType());
            u.setGrossWeight(p.grossWeight());
            u.setWeightUom(p.weightUom());
            u.setVolume(p.volume());
            u.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            byCode.put(p.packageCode(), units.save(u));
        }
        for (PackageBody p : b.packages()) {
            AsnHandlingUnit u = byCode.get(p.packageCode());
            if (p.parentPackageCode() != null) {
                u.setParentId(byCode.get(p.parentPackageCode()).getId());
                units.save(u);
            }
            for (PackContent c : p.contents() == null ? List.<PackContent>of() : p.contents()) {
                AsnHuContent hc = new AsnHuContent(t, a.getId(), u.getId(), lineIds.get(c.lineNumber() - 1), c.quantity());
                hc.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                contents.save(hc);
            }
        }
    }

    private static Map<String, Object> data(AsnHeader a, Plan plan) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("asnNumber", a.getAsnNumber());
        d.put("revision", a.getRevision());
        d.put("supplierCode", a.getSupplierRef());
        d.put("facilityCode", a.getDestinationFacilityRef());
        d.put("expectedArrival", a.getExpectedArrival());
        d.put("purchaseOrders", List.copyOf(plan.orders().keySet()));
        d.put("lines", plan.lines().stream().map(r -> Map.of("poNumber", r.po().number(), "poLineNumber", r.line().number(),
                "scheduleNumber", r.schedule().number(), "itemCode", r.line().itemCode(), "quantity", r.body().quantity().toPlainString(),
                "uomCode", r.uom())).toList());
        return d;
    }
}
