package com.rollingstone.scm.warehouseoutbound.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.rollingstone.scm.warehouseoutbound.change.BusinessAudit;
import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.common.security.Permission;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.CancelBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.CancelLineBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.HoldBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.ShipBody;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.PickStrategy;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundCancellation;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundHold;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundOrder;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundShortage;
import com.rollingstone.scm.warehouseoutbound.outbound.ReleaseEligibility;
import com.rollingstone.scm.warehouseoutbound.outbound.ReleaseLine;
import com.rollingstone.scm.warehouseoutbound.outbound.ReleaseRequest;
import com.rollingstone.scm.warehouseoutbound.outbound.ShipmentLineProjection;
import com.rollingstone.scm.warehouseoutbound.outbound.ShipmentProjection;
import com.rollingstone.scm.warehouseoutbound.picking.PickBatch;
import com.rollingstone.scm.warehouseoutbound.picking.PickInventoryCommand;
import com.rollingstone.scm.warehouseoutbound.picking.PickLine;
import com.rollingstone.scm.warehouseoutbound.picking.PickRun;
import com.rollingstone.scm.warehouseoutbound.picking.PickWork;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices.AllocationInfo;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices.Reserved;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantContext;

/**
 * Commands on an outbound order: holds, cancelling what is not yet released to picking, release to picking (which
 * builds the pick run from what inventory holds for each line), and the stand-in shipment of a staged order.
 */
@Service
public class OutboundService {

    /** Version of the release rules recorded with each eligibility check. */
    static final int RELEASE_POLICY = 1;

    private final CommandRunner runner;
    private final TenantContext tenants;
    private final RemoteServices remote;
    private final OutboundState state;
    private final OutboundJournal journal;
    private final CommandLog log;
    private final InventoryDispatcher dispatcher;
    private final Numbers numbers;
    private final BodyCheck check;
    private final TransactionTemplate tx;
    private final TransactionTemplate separate;
    private final OutboundOrder.Repository orders;
    private final OutboundLine.Repository lines;
    private final OutboundHold.Repository holds;
    private final OutboundCancellation.Repository cancellations;
    private final OutboundShortage.Repository shortages;
    private final ReleaseEligibility.Repository eligibility;
    private final ReleaseRequest.Repository releases;
    private final ReleaseLine.Repository releaseLines;
    private final ShipmentProjection.Repository shipments;
    private final ShipmentLineProjection.Repository shipmentLines;
    private final PickStrategy.Repository strategies;
    private final PickRun.Repository runs;
    private final PickBatch.Repository batches;
    private final PickWork.Repository works;
    private final PickLine.Repository pickLines;
    private final PickInventoryCommand.Repository commands;

    public OutboundService(CommandRunner runner, TenantContext tenants, RemoteServices remote, OutboundState state, OutboundJournal journal,
                           CommandLog log, InventoryDispatcher dispatcher, Numbers numbers, BodyCheck check, PlatformTransactionManager txm,
                           OutboundOrder.Repository orders, OutboundLine.Repository lines, OutboundHold.Repository holds,
                           OutboundCancellation.Repository cancellations, OutboundShortage.Repository shortages,
                           ReleaseEligibility.Repository eligibility, ReleaseRequest.Repository releases, ReleaseLine.Repository releaseLines,
                           ShipmentProjection.Repository shipments, ShipmentLineProjection.Repository shipmentLines,
                           PickStrategy.Repository strategies, PickRun.Repository runs, PickBatch.Repository batches, PickWork.Repository works,
                           PickLine.Repository pickLines, PickInventoryCommand.Repository commands) {
        this.runner = runner;
        this.tenants = tenants;
        this.remote = remote;
        this.state = state;
        this.journal = journal;
        this.log = log;
        this.dispatcher = dispatcher;
        this.numbers = numbers;
        this.check = check;
        this.tx = new TransactionTemplate(txm);
        this.separate = new TransactionTemplate(txm);
        this.separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.orders = orders;
        this.lines = lines;
        this.holds = holds;
        this.cancellations = cancellations;
        this.shortages = shortages;
        this.eligibility = eligibility;
        this.releases = releases;
        this.releaseLines = releaseLines;
        this.shipments = shipments;
        this.shipmentLines = shipmentLines;
        this.strategies = strategies;
        this.runs = runs;
        this.batches = batches;
        this.works = works;
        this.pickLines = pickLines;
        this.commands = commands;
    }

    private OutboundOrder locked(CommandRunner.Ctx ctx, String number) {
        OutboundOrder o = orders.findByTenantIdAndOutboundNumber(ctx.tenantId(), number)
                .orElseThrow(() -> new ApiException.NotFound("Outbound order", number));
        return orders.lockById(o.getId());
    }

    private static boolean finished(OutboundOrder o) {
        return o.getStatus() == OutboundOrder.Status.SHIPPED || o.getStatus() == OutboundOrder.Status.CANCELLED
                || o.getStatus() == OutboundOrder.Status.SHORTED;
    }

    private boolean onHold(OutboundOrder o) {
        return holds.existsByTenantIdAndOrderIdAndStatus(o.getTenantId(), o.getId(), OutboundHold.Status.ACTIVE);
    }

    // ------------------------------------------------------------------ holds

    /** Put an outbound order on hold (one ACTIVE hold per type). Not on a finished order. */
    public long hold(String tenant, String number, HoldBody b) {
        check.valid(b);
        return runner.decide(tenant, Permission.RELEASE, number, b, ctx -> {
            OutboundOrder o = locked(ctx, number);
            if (finished(o)) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Outbound order " + number + " is " + o.getStatus() + ": nothing to hold");
            }
            String type = b.holdType().trim().toUpperCase(Locale.ROOT);
            if (!OutboundRequests.HOLD_TYPES.contains(type)) {
                throw new ApiException.BusinessRule("UNKNOWN_HOLD_TYPE", "holdType must be one of " + OutboundRequests.HOLD_TYPES);
            }
            boolean already = holds.findByTenantIdAndOrderIdOrderById(ctx.tenantId(), o.getId()).stream()
                    .anyMatch(h -> h.getStatus() == OutboundHold.Status.ACTIVE && h.getHoldType().equals(type));
            if (already) {
                throw new ApiException.Conflict("ALREADY_ON_HOLD", "Outbound order " + number + " already has an active " + type + " hold");
            }
            OutboundHold h = new OutboundHold(ctx.tenantId(), o.getId(), type, b.reasonCode().trim().toUpperCase(Locale.ROOT), blank(b.comment()));
            h.setStatus(OutboundHold.Status.ACTIVE);
            h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            holds.saveAndFlush(h);
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            Map<String, Object> data = InventoryDispatcher.header(o);
            data.put("holdType", type);
            data.put("reasonCode", h.getReasonCode());
            journal.event(ctx.tenantId(), "OutboundOrder", o.getId(), o.version(), number, "OutboundHoldPlaced", BusinessAudit.Operation.UPDATE,
                    "hold", o.getStatus().name(), h.getComment(), data);
            return o.getId();
        });
    }

    /** Release the active hold of a type. */
    public long releaseHold(String tenant, String number, String holdType, String comment) {
        return runner.decide(tenant, Permission.RELEASE, number, holdType, ctx -> {
            OutboundOrder o = locked(ctx, number);
            String type = holdType == null ? "" : holdType.trim().toUpperCase(Locale.ROOT);
            OutboundHold h = holds.findByTenantIdAndOrderIdOrderById(ctx.tenantId(), o.getId()).stream()
                    .filter(x -> x.getStatus() == OutboundHold.Status.ACTIVE && x.getHoldType().equals(type)).findFirst()
                    .orElseThrow(() -> new ApiException.Conflict("NOT_ON_HOLD", "Outbound order " + number + " has no active " + type + " hold"));
            h.setStatus(OutboundHold.Status.RELEASED);
            h.setReleasedAt(ctx.now());
            h.touch(ctx.who(), ctx.now());
            holds.saveAndFlush(h);
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            Map<String, Object> data = InventoryDispatcher.header(o);
            data.put("holdType", type);
            journal.event(ctx.tenantId(), "OutboundOrder", o.getId(), o.version(), number, "OutboundHoldReleased", BusinessAudit.Operation.UPDATE,
                    "hold.release", o.getStatus().name(), blank(comment), data);
            return o.getId();
        });
    }

    // ------------------------------------------------------------------ cancel (before release to picking)

    /** Cancel (part of) a line not yet released to picking; the reservation goes back to inventory (RELEASE command). */
    public long cancelLine(String tenant, String number, int lineNumber, CancelLineBody b) {
        check.valid(b);
        long id = runner.decide(tenant, Permission.RELEASE, number, b, ctx -> {
            OutboundOrder o = locked(ctx, number);
            requireReceived(o, "cancel lines");
            OutboundLine l0 = lines.findByTenantIdAndOrderIdAndLineNumber(ctx.tenantId(), o.getId(), lineNumber)
                    .orElseThrow(() -> new ApiException.NotFound("Outbound line", number + "/" + lineNumber));
            OutboundLine l = lines.lockById(l0.getId());
            BigDecimal open = OutboundState.open(l);
            BigDecimal qty = b.quantity() == null ? open : b.quantity();
            if (open.signum() <= 0) {
                throw new ApiException.Conflict("NOTHING_OPEN", "Line " + lineNumber + " of " + number + " has nothing open to cancel");
            }
            if (qty.compareTo(open) > 0) {
                throw new ApiException.BusinessRule("CANCEL_MORE_THAN_OPEN", "quantity: only " + OutboundJournal.plain(open) + " " + l.getBaseUom()
                        + " of line " + lineNumber + " is open");
            }
            cancel(ctx, o, l, qty, b.reasonCode(), b.comment());
            state.refresh(ctx, o, "LINE_CANCELLED", blank(b.comment()));
            return o.getId();
        });
        dispatcher.sendOrder(id);
        return id;
    }

    /** Cancel everything still open on an outbound order not yet released to picking. */
    public long cancel(String tenant, String number, CancelBody b) {
        check.valid(b);
        long id = runner.decide(tenant, Permission.RELEASE, number, b, ctx -> {
            OutboundOrder o = locked(ctx, number);
            requireReceived(o, "cancel it");
            int n = 0;
            for (OutboundLine l0 : lines.findByTenantIdAndOrderIdOrderByLineNumber(ctx.tenantId(), o.getId())) {
                OutboundLine l = lines.lockById(l0.getId());
                BigDecimal open = OutboundState.open(l);
                if (open.signum() > 0) {
                    cancel(ctx, o, l, open, b.reasonCode(), b.comment());
                    n++;
                }
            }
            if (n == 0) {
                throw new ApiException.Conflict("NOTHING_OPEN", "Outbound order " + number + " has nothing open to cancel");
            }
            state.refresh(ctx, o, "CANCELLED", blank(b.comment()));
            return o.getId();
        });
        dispatcher.sendOrder(id);
        return id;
    }

    private void requireReceived(OutboundOrder o, String what) {
        if (o.getStatus() != OutboundOrder.Status.RECEIVED) {
            throw new ApiException.Conflict("INVALID_TRANSITION", "Outbound order " + o.getOutboundNumber() + " is " + o.getStatus()
                    + ": only an order not yet released to picking can " + what + " (after release, pickers report short picks)");
        }
    }

    private void cancel(CommandRunner.Ctx ctx, OutboundOrder o, OutboundLine l, BigDecimal qty, String reason, String comment) {
        UUID command = UUID.randomUUID();
        OutboundCancellation x = new OutboundCancellation(ctx.tenantId(), l.getId(), OutboundJournal.bytes(command), qty,
                reason.trim().toUpperCase(Locale.ROOT), blank(comment));
        x.setStatus(OutboundCancellation.Status.PENDING_RELEASE);
        x.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        cancellations.saveAndFlush(x);
        l.setCancelledQty(l.getCancelledQty().add(qty));
        l.touch(ctx.who(), ctx.now());
        lines.saveAndFlush(l);
        log.release(ctx, o.getId(), l.getId(), l.getAllocationKey(), null, qty, null, x.getId());
    }

    // ------------------------------------------------------------------ release to picking

    /**
     * Release a RECEIVED outbound order to picking. Reads what inventory holds for every open line (GET
     * /allocations/{key}, before any transaction is open) and builds one pick run: pick work per source location, in
     * location order, and one pick line per reserved balance. What inventory no longer holds is short at once
     * (NOT_RESERVED) and reported to order management. Refused while on hold.
     */
    public long release(String tenant, String number, String comment) {
        TenantContext.Scope scope = tenants.operate(tenant, Permission.RELEASE);
        List<String> keys = tx.execute(s -> {
            OutboundOrder o = orders.findByTenantIdAndOutboundNumber(scope.tenantId(), number)
                    .orElseThrow(() -> new ApiException.NotFound("Outbound order", number));
            return lines.findByTenantIdAndOrderIdOrderByLineNumber(scope.tenantId(), o.getId()).stream()
                    .filter(l -> OutboundState.open(l).signum() > 0).map(OutboundLine::getAllocationKey).distinct().toList();
        });
        Map<String, AllocationInfo> held = new HashMap<>();
        for (String k : keys) {
            held.put(k, remote.allocation(scope.tenantId(), k));
        }
        Refusal[] refused = new Refusal[1];
        long id;
        try {
            id = release(tenant, number, comment, held, refused);
        } catch (ApiException e) {
            if (refused[0] != null) {
                recordRefusal(refused[0]); // after the rollback: the order's row lock is gone
            }
            throw e;
        }
        return id;
    }

    /** A refused release, recorded (ReleaseEligibility eligible = false) once the refusing transaction has rolled back. */
    private record Refusal(String tenantId, long orderId, String reason, String who, java.time.Instant at) {
    }

    private long release(String tenant, String number, String comment, Map<String, AllocationInfo> held, Refusal[] refused) {
        return runner.decide(tenant, Permission.RELEASE, number, comment, ctx -> {
            OutboundOrder o = locked(ctx, number);
            String refusal = o.getStatus() != OutboundOrder.Status.RECEIVED ? "WRONG_STATUS" : onHold(o) ? "ON_HOLD" : null;
            List<OutboundLine> open = lines.findByTenantIdAndOrderIdOrderByLineNumber(ctx.tenantId(), o.getId()).stream()
                    .filter(l -> OutboundState.open(l).signum() > 0).toList();
            if (refusal == null && open.isEmpty()) {
                refusal = "NOTHING_OPEN";
            }
            if (refusal != null) {
                refused[0] = new Refusal(ctx.tenantId(), o.getId(), refusal, ctx.who(), ctx.now());
                throw switch (refusal) {
                    case "ON_HOLD" -> new ApiException.Conflict("ON_HOLD", "Outbound order " + number + " is on hold: release the hold first");
                    case "NOTHING_OPEN" -> new ApiException.Conflict("NOTHING_OPEN", "Outbound order " + number + " has nothing open to pick");
                    default -> new ApiException.Conflict("INVALID_TRANSITION", "Outbound order " + number + " is " + o.getStatus()
                            + ": only a RECEIVED order is released to picking");
                };
            }
            PickStrategy strategy = strategies.applicable(ctx.tenantId(), o.getFacilityRef()).stream().findFirst()
                    .orElseThrow(() -> new ApiException.BusinessRule("NO_PICK_STRATEGY", "No ACTIVE pick strategy applies to facility "
                            + o.getFacilityRef() + ": add one (Setup > Pick strategies)"));
            ReleaseEligibility ok = new ReleaseEligibility(ctx.tenantId(), o.getId(), ctx.now(), true, null, RELEASE_POLICY);
            ok.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            eligibility.save(ok);
            ReleaseRequest rr = new ReleaseRequest(ctx.tenantId(), o.getId(), "REL-" + UUID.randomUUID().toString().replace("-", ""), "MANUAL", ctx.now());
            rr.setStatus("ACCEPTED");
            rr.setAcceptedAt(ctx.now());
            rr.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            releases.saveAndFlush(rr);
            Plan plan = plan(open, held);
            List<Map<String, Object>> notReserved = new ArrayList<>();
            for (OutboundLine l0 : open) {
                OutboundLine l = lines.lockById(l0.getId());
                BigDecimal toPick = plan.toPick.getOrDefault(l.getId(), BigDecimal.ZERO);
                if (toPick.signum() > 0) {
                    ReleaseLine rl = new ReleaseLine(ctx.tenantId(), o.getId(), rr.getId(), l.getId(), toPick);
                    rl.setStatus("RELEASED");
                    rl.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                    releaseLines.save(rl);
                }
                AllocationInfo info = held.get(l.getAllocationKey());
                if (info != null) {
                    dispatcher.mirror(ctx, l, info);
                }
                BigDecimal missing = OutboundState.open(l).subtract(toPick);
                if (missing.signum() > 0) {
                    OutboundShortage s = new OutboundShortage(ctx.tenantId(), l.getId(), missing, "NOT_RESERVED", null);
                    s.setStatus(OutboundShortage.Status.REPORTED);
                    s.setResolutionCode("BACKORDER_IN_ORDER_MANAGEMENT");
                    s.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                    shortages.save(s);
                    l.setShortQty(l.getShortQty().add(missing));
                    l.touch(ctx.who(), ctx.now());
                    lines.saveAndFlush(l);
                    notReserved.add(InventoryDispatcher.lineEntry(l, missing, info));
                }
            }
            if (!plan.stops.isEmpty()) {
                buildRun(ctx, o, rr, strategy, plan);
            }
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            Map<String, Object> data = InventoryDispatcher.header(o);
            data.put("strategy", strategy.getCode());
            data.put("pickLines", plan.stops.values().stream().mapToInt(List::size).sum());
            data.put("locations", plan.stops.size());
            journal.event(ctx.tenantId(), "OutboundOrder", o.getId(), o.version(), number, "OutboundReleasedToPicking",
                    BusinessAudit.Operation.UPDATE, "release", o.getStatus().name(), blank(comment), data);
            if (!notReserved.isEmpty()) {
                o.touch(ctx.who(), ctx.now());
                orders.saveAndFlush(o);
                Map<String, Object> s = InventoryDispatcher.header(o);
                s.put("kind", "NOT_RESERVED");
                s.put("reasonCode", "NOT_RESERVED");
                s.put("lines", notReserved);
                journal.event(ctx.tenantId(), "OutboundOrder", o.getId(), o.version(), number, "OutboundShorted",
                        BusinessAudit.Operation.UPDATE, "shorted", o.getStatus().name(), null, s);
            }
            state.refresh(ctx, o, "RELEASED_TO_PICKING", blank(comment));
            return o.getId();
        });
    }

    /** One stop of the picker's walk: a reserved balance and how much of a line to take from it. */
    record Stop(OutboundLine line, Reserved balance, BigDecimal qty) {
    }

    /** The pick plan: stops by location (sorted), and how much of each line can be picked at all. */
    record Plan(TreeMap<String, List<Stop>> stops, Map<Long, BigDecimal> toPick) {
    }

    /**
     * Shares each allocation's reserved balances among the lines that stand on it (lines in line order, balances in
     * location order); a line takes at most what is still open on it. Pure, unit-tested.
     */
    static Plan plan(List<OutboundLine> open, Map<String, AllocationInfo> held) {
        TreeMap<String, List<Stop>> stops = new TreeMap<>();
        Map<Long, BigDecimal> toPick = new LinkedHashMap<>();
        // what is taken of one allocation's reservation on one balance: allocations of different lines may hold the same
        // balance, each its own quantity, so the key is (allocation key, balance) - never the balance alone
        Map<String, BigDecimal> used = new HashMap<>();
        for (OutboundLine l : open.stream().sorted(Comparator.comparing(OutboundLine::getLineNumber)).toList()) {
            BigDecimal left = OutboundState.open(l);
            AllocationInfo info = held.get(l.getAllocationKey());
            if (info == null) {
                continue;
            }
            List<Reserved> bs = info.balances().stream()
                    .sorted(Comparator.comparing((Reserved r) -> r.locationCode() == null ? "" : r.locationCode()).thenComparing(Reserved::balanceId)).toList();
            for (Reserved b : bs) {
                if (left.signum() <= 0) {
                    break;
                }
                String slot = l.getAllocationKey() + "@" + b.balanceId();
                BigDecimal free = b.open().subtract(used.getOrDefault(slot, BigDecimal.ZERO));
                BigDecimal take = free.min(left);
                if (take.signum() <= 0) {
                    continue;
                }
                used.merge(slot, take, BigDecimal::add);
                left = left.subtract(take);
                toPick.merge(l.getId(), take, BigDecimal::add);
                stops.computeIfAbsent(b.locationCode() == null ? "?" : b.locationCode(), k -> new ArrayList<>()).add(new Stop(l, b, take));
            }
        }
        return new Plan(stops, toPick);
    }

    private void buildRun(CommandRunner.Ctx ctx, OutboundOrder o, ReleaseRequest rr, PickStrategy strategy, Plan plan) {
        String runNumber = numbers.next("PR");
        PickRun run = new PickRun(ctx.tenantId(), o.getFacilityRef(), null, strategy.getId(), o.getId(), rr.getId(), runNumber);
        run.setStatus(PickRun.Status.OPEN);
        run.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        runs.saveAndFlush(run);
        PickBatch batch = new PickBatch(ctx.tenantId(), run.getId(), runNumber + "-1", null);
        batch.setPriority(o.getPriority());
        batch.setStatus(PickBatch.Status.OPEN);
        batch.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        batches.saveAndFlush(batch);
        int seq = 0;
        for (Map.Entry<String, List<Stop>> e : plan.stops.entrySet()) {
            seq++;
            PickWork w = new PickWork(ctx.tenantId(), batch.getId(), runNumber + "-" + String.format("%02d", seq), o.getFacilityRef(), seq * 10, e.getKey());
            w.setPriority(o.getPriority());
            w.setStatus(PickWork.Status.OPEN);
            w.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            works.saveAndFlush(w);
            for (Stop s : e.getValue()) {
                PickLine p = new PickLine(ctx.tenantId(), w.getId(), s.line().getId(), o.getId(), s.line().getOrderLineNumber(), s.line().getAllocationKey(),
                        s.balance().balanceId(), s.line().getItemRef(), o.getOwnerRef(), e.getKey(), s.balance().lotCode(), s.balance().lpn(),
                        s.line().getBaseUom(), s.qty());
                p.setPickedQty(BigDecimal.ZERO);
                p.setShortQty(BigDecimal.ZERO);
                p.setStatus(PickLine.Status.OPEN);
                p.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                pickLines.save(p);
            }
            journal.workStatus(ctx, w, null, "RELEASED_TO_PICKING");
        }
        pickLines.flush();
    }

    /** The refusal is evidence even though the release fails: it is written in its own transaction. */
    private void recordRefusal(Refusal r) {
        separate.executeWithoutResult(s -> {
            ReleaseEligibility no = new ReleaseEligibility(r.tenantId(), r.orderId(), r.at(), false, r.reason(), RELEASE_POLICY);
            no.initialize(GovernedEntity.Lifecycle.ACTIVE, r.who(), r.at());
            eligibility.saveAndFlush(no);
        });
    }

    // ------------------------------------------------------------------ ship (stand-in)

    /**
     * What left the building for a STAGED outbound order (stand-in until shipping-service): everything picked ships.
     * Every ISSUE of its picks must be confirmed by inventory first; not on hold. Order management hears OutboundShipped.
     */
    public long ship(String tenant, String number, ShipBody b0) {
        // carrier codes are upper case; "ups" typed on a dock terminal is UPS
        ShipBody b = new ShipBody(b0.carrierCode() == null || b0.carrierCode().isBlank() ? null : b0.carrierCode().trim().toUpperCase(Locale.ROOT),
                b0.trackingNumber() == null || b0.trackingNumber().isBlank() ? null : b0.trackingNumber().trim(), b0.comment());
        check.valid(b);
        return runner.decide(tenant, Permission.SHIP, number, b, ctx -> {
            OutboundOrder o = locked(ctx, number);
            if (o.getStatus() != OutboundOrder.Status.STAGED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Outbound order " + number + " is " + o.getStatus()
                        + ": only a STAGED order (picked, every container handed off) is shipped");
            }
            if (onHold(o)) {
                throw new ApiException.Conflict("ON_HOLD", "Outbound order " + number + " is on hold: release the hold first");
            }
            long waiting = commands.findByTenantIdAndOutboundOrderRefOrderById(ctx.tenantId(), o.getId()).stream()
                    .filter(c -> c.getCommandType() == PickInventoryCommand.Type.ISSUE && c.getStatus() != PickInventoryCommand.Status.CONFIRMED).count();
            if (waiting > 0) {
                throw new ApiException.Conflict("INVENTORY_NOT_CONFIRMED", waiting + " pick(s) of " + number
                        + " are not confirmed by inventory yet (PENDING or FAILED): wait, or resend the failed ones");
            }
            String carrier = b.carrierCode() == null || b.carrierCode().isBlank() ? null : b.carrierCode().trim().toUpperCase(Locale.ROOT);
            ShipmentProjection sh = new ShipmentProjection(ctx.tenantId(), o.getId(), numbers.next("SH"));
            sh.setStatus("SHIPPED");
            sh.setCarrierRef(carrier);
            sh.setTrackingNumber(blank(b.trackingNumber()));
            sh.setShippedAt(ctx.now());
            sh.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            shipments.saveAndFlush(sh);
            List<Map<String, Object>> lv = new ArrayList<>();
            for (OutboundLine l0 : lines.findByTenantIdAndOrderIdOrderByLineNumber(ctx.tenantId(), o.getId())) {
                OutboundLine l = lines.lockById(l0.getId());
                BigDecimal q = l.getPickedQty().subtract(l.getShippedQty());
                if (q.signum() <= 0) {
                    continue;
                }
                ShipmentLineProjection sl = new ShipmentLineProjection(ctx.tenantId(), o.getId(), sh.getId(), l.getId(),
                        OutboundJournal.bytes(UUID.randomUUID()), q, ctx.now());
                sl.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                shipmentLines.save(sl);
                l.setShippedQty(l.getShippedQty().add(q));
                l.touch(ctx.who(), ctx.now());
                lines.saveAndFlush(l);
                lv.add(InventoryDispatcher.lineEntry(l, q, null));
            }
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            Map<String, Object> data = InventoryDispatcher.header(o);
            data.put("shipmentNumber", sh.getShipmentRef());
            data.put("carrierCode", carrier);
            data.put("trackingNumber", sh.getTrackingNumber());
            data.put("shippedAt", ctx.now().toString());
            data.put("lines", lv);
            journal.event(ctx.tenantId(), "OutboundOrder", o.getId(), o.version(), number, "OutboundShipped", BusinessAudit.Operation.UPDATE,
                    "ship", "SHIPPED", blank(b.comment()), data);
            state.refresh(ctx, o, "SHIPPED", blank(b.comment()));
            return o.getId();
        });
    }

    static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
