package com.rollingstone.scm.warehouseoutbound.engine;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.warehouseoutbound.change.BusinessAudit;
import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.common.security.Permission;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.ClaimBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.ConfirmBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.HandoffBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.SerialsBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.ShortBody;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.PickStrategy;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundHold;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundOrder;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundShortage;
import com.rollingstone.scm.warehouseoutbound.picking.PickBatch;
import com.rollingstone.scm.warehouseoutbound.picking.PickConfirmation;
import com.rollingstone.scm.warehouseoutbound.picking.PickContainer;
import com.rollingstone.scm.warehouseoutbound.picking.PickHandoff;
import com.rollingstone.scm.warehouseoutbound.picking.PickHandoffLine;
import com.rollingstone.scm.warehouseoutbound.picking.PickInventoryCommand;
import com.rollingstone.scm.warehouseoutbound.picking.PickLine;
import com.rollingstone.scm.warehouseoutbound.picking.PickRun;
import com.rollingstone.scm.warehouseoutbound.picking.PickWork;
import com.rollingstone.scm.warehouseoutbound.picking.ShortPick;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices.LocationInfo;

/**
 * What a picker does: take pick work, confirm picks into a container (stock is issued in inventory), report what is not
 * there (the reservation is released and order management backorders it), and put full containers down at staging.
 * Every command locks the outbound order first, then the pick work: one order for all of them.
 */
@Service
public class PickingService {

    private final CommandRunner runner;
    private final com.rollingstone.scm.warehouseoutbound.tenant.TenantContext tenants;
    private final RemoteServices remote;
    private final OutboundState state;
    private final OutboundJournal journal;
    private final CommandLog log;
    private final InventoryDispatcher dispatcher;
    private final BodyCheck check;
    private final OutboundOrder.Repository orders;
    private final OutboundLine.Repository lines;
    private final OutboundHold.Repository holds;
    private final OutboundShortage.Repository shortages;
    private final PickStrategy.Repository strategies;
    private final PickRun.Repository runs;
    private final PickBatch.Repository batches;
    private final PickWork.Repository works;
    private final PickLine.Repository pickLines;
    private final PickContainer.Repository containers;
    private final PickConfirmation.Repository confirmations;
    private final ShortPick.Repository shorts;
    private final PickHandoff.Repository handoffs;
    private final PickHandoffLine.Repository handoffLines;
    private final PickSerials serials;
    private final PickInventoryCommand.Repository commands;

    public PickingService(CommandRunner runner, com.rollingstone.scm.warehouseoutbound.tenant.TenantContext tenants, RemoteServices remote, OutboundState state, OutboundJournal journal, CommandLog log,
                          InventoryDispatcher dispatcher, BodyCheck check, OutboundOrder.Repository orders, OutboundLine.Repository lines,
                          OutboundHold.Repository holds, OutboundShortage.Repository shortages, PickStrategy.Repository strategies,
                          PickRun.Repository runs, PickBatch.Repository batches, PickWork.Repository works, PickLine.Repository pickLines,
                          PickContainer.Repository containers, PickConfirmation.Repository confirmations, ShortPick.Repository shorts,
                          PickHandoff.Repository handoffs, PickHandoffLine.Repository handoffLines, PickSerials serials,
                          PickInventoryCommand.Repository commands) {
        this.runner = runner;
        this.tenants = tenants;
        this.remote = remote;
        this.state = state;
        this.journal = journal;
        this.log = log;
        this.dispatcher = dispatcher;
        this.check = check;
        this.orders = orders;
        this.lines = lines;
        this.holds = holds;
        this.shortages = shortages;
        this.strategies = strategies;
        this.runs = runs;
        this.batches = batches;
        this.works = works;
        this.pickLines = pickLines;
        this.containers = containers;
        this.confirmations = confirmations;
        this.shorts = shorts;
        this.handoffs = handoffs;
        this.handoffLines = handoffLines;
        this.serials = serials;
        this.commands = commands;
    }

    /** The work's run (by its batch). */
    private PickRun runOf(PickWork w) {
        PickBatch b = batches.findById(w.getBatchId()).orElseThrow();
        return runs.findById(b.getRunId()).orElseThrow();
    }

    /** Locks in the shared order: outbound order, then pick work. */
    private record Locked(OutboundOrder order, PickRun run, PickWork work) {
    }

    private Locked lock(CommandRunner.Ctx ctx, String workNumber) {
        PickWork w0 = works.findByTenantIdAndWorkNumber(ctx.tenantId(), workNumber)
                .orElseThrow(() -> new ApiException.NotFound("Pick work", workNumber));
        PickRun r = runOf(w0);
        OutboundOrder o = orders.lockById(r.getOutboundOrderRef());
        PickWork w = works.lockById(w0.getId());
        return new Locked(o, r, w);
    }

    /** Pickers act on work that is theirs (a supervisor on anyone's); taking unassigned work makes it theirs. */
    private void own(CommandRunner.Ctx ctx, PickWork w) {
        if (w.getStatus() == PickWork.Status.COMPLETED || w.getStatus() == PickWork.Status.CANCELLED) {
            throw new ApiException.Conflict("WORK_CLOSED", "Pick work " + w.getWorkNumber() + " is " + w.getStatus());
        }
        String me = ctx.worker();
        if (w.getWorkerSubject() == null) {
            PickWork.Status before = w.getStatus();
            w.setWorkerSubject(me);
            w.setAssignedAt(ctx.now());
            if (w.getStatus() == PickWork.Status.OPEN) {
                w.setStatus(PickWork.Status.ASSIGNED);
            }
            w.touch(ctx.who(), ctx.now());
            works.saveAndFlush(w);
            journal.workStatus(ctx, w, before.name(), "CLAIMED");
        } else if (!w.getWorkerSubject().equals(me) && !ctx.can(Permission.SUPERVISE)) {
            throw new ApiException.Conflict("WORK_ASSIGNED_TO_OTHER", "Pick work " + w.getWorkNumber() + " is assigned to " + w.getWorkerSubject()
                    + ": only they or a supervisor can work it");
        }
    }

    private void notOnHold(OutboundOrder o) {
        if (holds.existsByTenantIdAndOrderIdAndStatus(o.getTenantId(), o.getId(), OutboundHold.Status.ACTIVE)) {
            throw new ApiException.Conflict("ON_HOLD", "Outbound order " + o.getOutboundNumber() + " is on hold: picking stops until it is released");
        }
    }

    private PickLine lineOf(CommandRunner.Ctx ctx, PickWork w, long pickLineId) {
        PickLine p = pickLines.findByTenantIdAndId(ctx.tenantId(), pickLineId)
                .orElseThrow(() -> new ApiException.NotFound("Pick line", String.valueOf(pickLineId)));
        if (!p.getWorkId().equals(w.getId())) {
            throw new ApiException.BusinessRule("PICK_LINE_NOT_IN_WORK", "Pick line " + pickLineId + " is not part of pick work " + w.getWorkNumber());
        }
        return pickLines.lockById(p.getId());
    }

    // ------------------------------------------------------------------ claim / unassign

    /** Take pick work (or, for a supervisor, give it to someone named). */
    public long claim(String tenant, String workNumber, ClaimBody b) {
        check.valid(b);
        return runner.decide(tenant, Permission.PICK, workNumber, b, ctx -> {
            Locked k = lock(ctx, workNumber);
            PickWork w = k.work();
            if (w.getStatus() == PickWork.Status.COMPLETED || w.getStatus() == PickWork.Status.CANCELLED) {
                throw new ApiException.Conflict("WORK_CLOSED", "Pick work " + workNumber + " is " + w.getStatus());
            }
            String worker = b == null || b.worker() == null || b.worker().isBlank() ? ctx.worker() : b.worker().trim();
            if (!worker.equals(ctx.worker()) && !ctx.can(Permission.SUPERVISE)) {
                throw new ApiException.Forbidden("SUPERVISOR_ONLY", "Only a supervisor gives pick work to someone else");
            }
            if (w.getWorkerSubject() != null && !w.getWorkerSubject().equals(ctx.worker()) && !ctx.can(Permission.SUPERVISE)) {
                throw new ApiException.Conflict("WORK_ASSIGNED_TO_OTHER", "Pick work " + workNumber + " is assigned to " + w.getWorkerSubject());
            }
            if (worker.equals(w.getWorkerSubject())) {
                return w.getId();
            }
            PickWork.Status before = w.getStatus();
            w.setWorkerSubject(worker);
            w.setAssignedAt(ctx.now());
            if (w.getStatus() == PickWork.Status.OPEN) {
                w.setStatus(PickWork.Status.ASSIGNED);
            }
            w.touch(ctx.who(), ctx.now());
            works.saveAndFlush(w);
            journal.workStatus(ctx, w, before.name(), worker.equals(ctx.worker()) ? "CLAIMED" : "ASSIGNED");
            journal.event(ctx.tenantId(), "PickWork", w.getId(), w.version(), workNumber, "PickWorkAssigned", BusinessAudit.Operation.UPDATE,
                    "pick-work.assign", w.getStatus().name(), null, Map.of("workNumber", workNumber, "worker", worker,
                            "outboundNumber", k.order().getOutboundNumber()));
            return w.getId();
        });
    }

    /** Give work back (nothing picked from it yet): it is open for anyone again. A supervisor can unassign anyone's. */
    public long unassign(String tenant, String workNumber) {
        return runner.decide(tenant, Permission.PICK, workNumber, workNumber, ctx -> {
            Locked k = lock(ctx, workNumber);
            PickWork w = k.work();
            if (w.getStatus() != PickWork.Status.ASSIGNED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Pick work " + workNumber + " is " + w.getStatus()
                        + ": only ASSIGNED work with nothing picked is given back");
            }
            if (!ctx.worker().equals(w.getWorkerSubject()) && !ctx.can(Permission.SUPERVISE)) {
                throw new ApiException.Conflict("WORK_ASSIGNED_TO_OTHER", "Pick work " + workNumber + " is assigned to " + w.getWorkerSubject());
            }
            w.setWorkerSubject(null);
            w.setAssignedAt(null);
            w.setStatus(PickWork.Status.OPEN);
            w.touch(ctx.who(), ctx.now());
            works.saveAndFlush(w);
            journal.workStatus(ctx, w, PickWork.Status.ASSIGNED.name(), "UNASSIGNED");
            return w.getId();
        });
    }

    // ------------------------------------------------------------------ confirm

    /**
     * Picked {@code quantity} of a pick line into a container. The container (barcode) is opened for the pick run on its
     * first scan; one that belongs to another run, or is already handed off, is refused. Inventory issues the quantity
     * from the pick line's balance (ISSUE command). Idempotency-Key: a picker's retried scan is counted once.
     */
    public CommandRunner.Result confirm(String tenant, String workNumber, ConfirmBody b0, String key, String source) {
        // a scan left empty (no lot, no LPN on the label) means "not scanned", not an invalid code
        ConfirmBody b = new ConfirmBody(b0.pickLineId(), b0.quantity(), b0.containerBarcode(), emptyToNull(b0.lotCode()), emptyToNull(b0.lpn()),
                b0.serialNumbers() == null || b0.serialNumbers().isEmpty() ? null : b0.serialNumbers());
        check.valid(b);
        PickSerials.Shelf shelf = shelf(tenantOf(tenant), b.pickLineId(), false);
        CommandRunner.Result r = runner.run(tenant, Permission.PICK, "pick-confirm:" + workNumber, key, source, workNumber, b, ctx -> {
            Locked k = lock(ctx, workNumber);
            OutboundOrder o = k.order();
            notOnHold(o);
            own(ctx, k.work());
            PickLine p = lineOf(ctx, k.work(), b.pickLineId());
            BigDecimal open = OutboundState.open(p);
            if (open.signum() <= 0) {
                throw new ApiException.Conflict("NOTHING_OPEN", "Pick line " + p.getId() + " has nothing left to pick");
            }
            if (b.quantity().compareTo(open) > 0) {
                throw new ApiException.BusinessRule("OVER_PICK", "quantity: only " + OutboundJournal.plain(open) + " " + p.getUom() + " of "
                        + p.getItemRef() + " is left to pick on this line");
            }
            if (b.lotCode() != null && p.getLotCode() != null && !b.lotCode().equalsIgnoreCase(p.getLotCode())) {
                throw new ApiException.BusinessRule("WRONG_LOT", "lotCode: this pick is for lot " + p.getLotCode() + ", not " + b.lotCode());
            }
            if (b.lpn() != null && p.getLpn() != null && !b.lpn().equalsIgnoreCase(p.getLpn())) {
                throw new ApiException.BusinessRule("WRONG_LPN", "lpn: this pick is from " + p.getLpn() + ", not " + b.lpn());
            }
            List<String> units = PickSerials.check(p, b.quantity(), b.serialNumbers(), shelf);
            PickContainer c = container(ctx, k.run(), o, b.containerBarcode().trim().toUpperCase(Locale.ROOT));
            PickConfirmation pc = new PickConfirmation(ctx.tenantId(), p.getId(), null, c.getId(), OutboundJournal.bytes(UUID.randomUUID()), b.quantity(),
                    p.getLpn(), p.getLotCode(), ctx.now());
            pc.setStatus(PickConfirmation.Status.PENDING_ISSUE);
            pc.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            confirmations.saveAndFlush(pc);
            serials.keep(ctx, p, pc, units);
            p.setPickedQty(p.getPickedQty().add(b.quantity()));
            p.touch(ctx.who(), ctx.now());
            pickLines.saveAndFlush(p);
            OutboundLine l = lines.lockById(p.getOutboundLineRef());
            l.setPickedQty(l.getPickedQty().add(b.quantity()));
            l.touch(ctx.who(), ctx.now());
            lines.saveAndFlush(l);
            log.issue(ctx, o.getId(), l.getId(), p.getAllocationKey(), p.getBalanceRef(), b.quantity(), pc.getId());
            state.refreshWork(ctx, k.work());
            PickWork w = k.work();
            w.touch(ctx.who(), ctx.now());
            works.saveAndFlush(w); // a new row version for this event, even when the work's status did not move
            journal.event(ctx.tenantId(), "PickWork", w.getId(), w.version(), workNumber, "PickConfirmed",
                    BusinessAudit.Operation.UPDATE, "pick.confirm", w.getStatus().name(), null,
                    Map.of("workNumber", workNumber, "outboundNumber", o.getOutboundNumber(), "pickLineId", p.getId(), "itemCode", p.getItemRef(),
                            "location", p.getLocationRef(), "quantity", OutboundJournal.plain(b.quantity()), "uom", p.getUom(),
                            "container", c.getBarcode(), "serialNumbers", units));
            state.refresh(ctx, o, "PICKED", null);
            return w.getId();
        });
        dispatcher.sendOrder(runOf(works.findById(r.id()).orElseThrow()).getOutboundOrderRef());
        return r;
    }

    /** What inventory has where this line is picked; asked only when it matters, and with no transaction open. */
    private PickSerials.Shelf shelf(String tenantId, Long pickLineId, boolean always) {
        return pickLines.findByTenantIdAndId(tenantId, pickLineId).filter(p -> always || p.isSerialRequired())
                .map(p -> serials.look(tenantId, p.getBalanceRef())).orElse(PickSerials.Shelf.NOT_ASKED);
    }

    /**
     * Inventory refused a pick because of its serial numbers (the unit was moved or booked out in the meantime, or nobody
     * named it): a supervisor says which units are in the tote, and the pick is sent to inventory again.
     */
    public long correctSerials(String tenant, String workNumber, long confirmationId, SerialsBody b) {
        check.valid(b);
        String t = tenants.operate(tenant, Permission.SUPERVISE).tenantId();
        PickConfirmation seen = confirmations.findByTenantIdAndId(t, confirmationId).orElseThrow(() -> new ApiException.NotFound("Pick", String.valueOf(confirmationId)));
        PickSerials.Shelf shelf = shelf(t, seen.getPickLineId(), true);
        long[] orderId = new long[1];
        long id = runner.decide(tenant, Permission.SUPERVISE, workNumber, b, ctx -> {
            Locked k = lock(ctx, workNumber);
            orderId[0] = k.order().getId();
            PickLine p = lineOf(ctx, k.work(), seen.getPickLineId());
            PickInventoryCommand c = commands.findByTenantIdAndConfirmationId(ctx.tenantId(), confirmationId).map(x -> commands.lockById(x.getId())).orElseThrow();
            if (c.getStatus() != PickInventoryCommand.Status.FAILED) {
                throw new ApiException.Conflict("PICK_NOT_FAILED", "Inventory did not refuse this pick (" + c.getStatus() + "): its serial numbers stand");
            }
            if (!PickSerials.refused(c)) {
                throw new ApiException.Conflict("PICK_NOT_REFUSED_FOR_SERIALS", "Inventory refused this pick for another reason: put that right, then send it again from the outbound order");
            }
            if (shelf.unavailable() != null) {
                throw shelf.unavailable();
            }
            if (!p.isSerialRequired() && !shelf.serials().isEmpty()) {
                p.setSerialRequired(true); // released before serial numbers were asked for
                p.touch(ctx.who(), ctx.now());
                pickLines.saveAndFlush(p);
            }
            PickConfirmation pc = confirmations.findByTenantIdAndId(ctx.tenantId(), confirmationId).orElseThrow();
            List<String> units = PickSerials.check(p, pc.getQty(), b.serialNumbers(), shelf);
            List<String> before = serials.of(ctx.tenantId(), confirmationId);
            serials.replace(ctx, p, pc, units);
            pc.setStatus(PickConfirmation.Status.PENDING_ISSUE);
            pc.touch(ctx.who(), ctx.now());
            confirmations.saveAndFlush(pc);
            c.setStatus(PickInventoryCommand.Status.PENDING);
            c.setAttempts(0);
            c.setNextAttemptAt(ctx.now());
            c.touch(ctx.who(), ctx.now());
            commands.saveAndFlush(c);
            PickWork w = k.work();
            w.touch(ctx.who(), ctx.now());
            works.saveAndFlush(w);
            journal.event(ctx.tenantId(), "PickWork", w.getId(), w.version(), workNumber, "PickSerialsCorrected", BusinessAudit.Operation.UPDATE,
                    "pick.correct-serials", w.getStatus().name(), null, Map.of("workNumber", workNumber, "outboundNumber", k.order().getOutboundNumber(),
                            "itemCode", p.getItemRef(), "before", before, "serialNumbers", units));
            return w.getId();
        });
        dispatcher.sendOrder(orderId[0]);
        return id;
    }

    /** The run's container with this barcode, opened on first scan. A tote still OPEN in another run is in use. */
    private PickContainer container(CommandRunner.Ctx ctx, PickRun run, OutboundOrder o, String barcode) {
        PickContainer c = containers.findByTenantIdAndRunIdAndBarcode(ctx.tenantId(), run.getId(), barcode).orElse(null);
        if (c == null) {
            boolean busy = containers.findByTenantIdAndBarcodeAndStatus(ctx.tenantId(), barcode, PickContainer.Status.OPEN).stream()
                    .anyMatch(x -> !x.getRunId().equals(run.getId()));
            if (busy) {
                throw new ApiException.Conflict("CONTAINER_IN_OTHER_RUN", "Container " + barcode + " is in use for another pick run: take an empty one");
            }
            String type = strategies.findById(run.getStrategyId()).map(PickStrategy::getContainerType).orElse("TOTE");
            c = new PickContainer(ctx.tenantId(), run.getId(), barcode, type, o.getId());
            c.setStatus(PickContainer.Status.OPEN);
            c.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            return containers.saveAndFlush(c);
        }
        c = containers.lockById(c.getId());
        if (c.getStatus() != PickContainer.Status.OPEN) {
            throw new ApiException.Conflict("CONTAINER_HANDED_OFF", "Container " + barcode + " is already handed off to staging: take an empty one");
        }
        return c;
    }

    // ------------------------------------------------------------------ short

    /**
     * Not there: (part of) a pick line is short. The reservation of that balance goes back to inventory (RELEASE) and,
     * once inventory confirms, order management hears OutboundShorted and backorders the quantity.
     */
    public long shortPick(String tenant, String workNumber, ShortBody b) {
        check.valid(b);
        long[] orderId = new long[1];
        long id = runner.decide(tenant, Permission.PICK, workNumber, b, ctx -> {
            Locked k = lock(ctx, workNumber);
            OutboundOrder o = k.order();
            orderId[0] = o.getId();
            own(ctx, k.work());
            PickLine p = lineOf(ctx, k.work(), b.pickLineId());
            BigDecimal open = OutboundState.open(p);
            if (open.signum() <= 0) {
                throw new ApiException.Conflict("NOTHING_OPEN", "Pick line " + p.getId() + " has nothing left to pick");
            }
            BigDecimal qty = b.quantity() == null ? open : b.quantity();
            if (qty.compareTo(open) > 0) {
                throw new ApiException.BusinessRule("SHORT_MORE_THAN_OPEN", "quantity: only " + OutboundJournal.plain(open) + " " + p.getUom()
                        + " is left on this pick line");
            }
            String reason = b.reasonCode().trim().toUpperCase(Locale.ROOT);
            if (!OutboundRequests.SHORT_REASONS.contains(reason)) {
                throw new ApiException.BusinessRule("UNKNOWN_SHORT_REASON", "reasonCode must be one of " + OutboundRequests.SHORT_REASONS);
            }
            ShortPick sp = new ShortPick(ctx.tenantId(), p.getId(), OutboundJournal.bytes(UUID.randomUUID()), reason, qty, OutboundService.blank(b.comment()));
            sp.setResolution("PENDING");
            sp.setStatus(ShortPick.Status.PENDING_RELEASE);
            sp.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            shorts.saveAndFlush(sp);
            p.setShortQty(p.getShortQty().add(qty));
            p.touch(ctx.who(), ctx.now());
            pickLines.saveAndFlush(p);
            OutboundLine l = lines.lockById(p.getOutboundLineRef());
            l.setShortQty(l.getShortQty().add(qty));
            l.touch(ctx.who(), ctx.now());
            lines.saveAndFlush(l);
            OutboundShortage s = new OutboundShortage(ctx.tenantId(), l.getId(), qty, "SHORT_PICK", sp.getId());
            s.setStatus(OutboundShortage.Status.OPEN);
            s.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            shortages.save(s);
            log.release(ctx, o.getId(), l.getId(), p.getAllocationKey(), p.getBalanceRef(), qty, sp.getId(), null);
            state.refreshWork(ctx, k.work());
            PickWork w = k.work();
            w.touch(ctx.who(), ctx.now());
            works.saveAndFlush(w); // a new row version for this event, even when the work's status did not move
            journal.event(ctx.tenantId(), "PickWork", w.getId(), w.version(), workNumber, "PickShorted",
                    BusinessAudit.Operation.UPDATE, "pick.short", w.getStatus().name(), sp.getComment(),
                    Map.of("workNumber", workNumber, "outboundNumber", o.getOutboundNumber(), "pickLineId", p.getId(), "itemCode", p.getItemRef(),
                            "location", p.getLocationRef(), "quantity", OutboundJournal.plain(qty), "uom", p.getUom(), "reasonCode", reason));
            state.refresh(ctx, o, "SHORT_PICK", sp.getComment());
            return w.getId();
        });
        dispatcher.sendOrder(orderId[0]);
        return id;
    }

    // ------------------------------------------------------------------ hand-off

    /** The OPEN container with this barcode (a tote is OPEN in one run at a time). */
    private PickContainer openContainer(CommandRunner.Ctx ctx, String code) {
        return containers.findByTenantIdAndBarcodeAndStatus(ctx.tenantId(), code, PickContainer.Status.OPEN).stream().findFirst()
                .orElseThrow(() -> new ApiException.NotFound("Open container", code));
    }

    /**
     * Put a container down at a staging location (default: the pick strategy's). It must hold something; the location
     * must be a usable location of the order's facility. Once every container with picks is handed off and nothing is
     * left to pick, the order is STAGED.
     */
    public long handoff(String tenant, String barcode, HandoffBody b) {
        check.valid(b);
        String code = barcode == null ? "" : barcode.trim().toUpperCase(Locale.ROOT);
        // which location: read first, then checked with warehouse-config with no transaction open
        String[] target = runner.decide(tenant, Permission.PICK, code, code, ctx -> {
            PickContainer c = openContainer(ctx, code);
            PickRun run = runs.findById(c.getRunId()).orElseThrow();
            String loc = b == null || b.location() == null || b.location().isBlank()
                    ? strategies.findById(run.getStrategyId()).map(PickStrategy::getStagingLocationRef).orElse(null)
                    : b.location().trim().toUpperCase(Locale.ROOT);
            if (loc == null) {
                throw new ApiException.BusinessRule("NO_STAGING_LOCATION", "location: the pick strategy names no staging location, so give one");
            }
            return new String[] {run.getFacilityRef(), loc};
        });
        LocationInfo where = remote.location(tenantOf(tenant), target[0], target[1], "location");
        return runner.decide(tenant, Permission.PICK, code, b, ctx -> {
            PickContainer c0 = openContainer(ctx, code);
            PickRun run = runs.findById(c0.getRunId()).orElseThrow();
            OutboundOrder o = orders.lockById(run.getOutboundOrderRef());
            PickContainer c = containers.lockById(c0.getId());
            if (c.getStatus() != PickContainer.Status.OPEN) {
                throw new ApiException.Conflict("CONTAINER_HANDED_OFF", "Container " + code + " is already handed off");
            }
            List<PickConfirmation> in = confirmations.findByTenantIdAndContainerIdOrderById(ctx.tenantId(), c.getId());
            if (in.isEmpty()) {
                throw new ApiException.Conflict("CONTAINER_EMPTY", "Container " + code + " holds no picks: nothing to hand off");
            }
            PickHandoff h = new PickHandoff(ctx.tenantId(), c.getId(), OutboundJournal.bytes(UUID.randomUUID()), where.barcode(), "STAGING");
            h.setStatus("COMPLETED");
            h.setHandedAt(ctx.now());
            h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            handoffs.saveAndFlush(h);
            for (PickConfirmation pc : in) {
                PickHandoffLine hl = new PickHandoffLine(ctx.tenantId(), h.getId(), pc.getId(), pc.getQty());
                hl.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                handoffLines.save(hl);
            }
            c.setStatus(PickContainer.Status.HANDED_OFF);
            c.touch(ctx.who(), ctx.now());
            containers.saveAndFlush(c);
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            Map<String, Object> data = InventoryDispatcher.header(o);
            data.put("container", code);
            data.put("location", where.barcode());
            data.put("picks", in.size());
            journal.event(ctx.tenantId(), "OutboundOrder", o.getId(), o.version(), o.getOutboundNumber(), "ContainerHandedOff",
                    BusinessAudit.Operation.UPDATE, "handoff", o.getStatus().name(), null, data);
            state.refresh(ctx, o, "HANDED_OFF", null);
            return o.getId();
        });
    }

    private String tenantOf(String tenant) {
        return tenants.operate(tenant, Permission.PICK).tenantId();
    }

    private static String emptyToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
