package com.rollingstone.scm.inventory.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.inventory.catalog.handlers.InventoryRefs;
import com.rollingstone.scm.inventory.change.BusinessAudit;
import com.rollingstone.scm.inventory.change.ChangeRecorder;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.engine.StockRequests.CountPlanRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.ObservationRequest;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.HandlingUnit;
import com.rollingstone.scm.inventory.model.InventoryLot;
import com.rollingstone.scm.inventory.model.InventoryOwner;
import com.rollingstone.scm.inventory.model.StockStatus;
import com.rollingstone.scm.inventory.remote.RemoteServices;
import com.rollingstone.scm.inventory.remote.RemoteServices.Ref;
import com.rollingstone.scm.inventory.stock.AdjustmentRequest;
import com.rollingstone.scm.inventory.stock.CountObservation;
import com.rollingstone.scm.inventory.stock.CountPlan;
import com.rollingstone.scm.inventory.stock.CountTask;
import com.rollingstone.scm.inventory.stock.CountVariance;
import com.rollingstone.scm.inventory.stock.InventoryLedger;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Stock counts. A supervisor plans a count of some locations (one task each), releases it to the floor, counters
 * record what they find, and every observation is compared with the system: matched, or a variance. A supervisor
 * accepts a variance - which asks for an adjustment, approved by a second person like any other - or rejects it,
 * which sends the location for a recount (the new round supersedes the old variance). Stock found where the system
 * had none gets a balance at zero first; stock the system has but nobody counted becomes a zero count when the plan
 * is closed. BLIND counts never show the counter the system quantity.
 */
@Service
public class CountService {

    private final CommandRunner runner;
    private final StockLedger ledger;
    private final StockViews views;
    private final InventoryRefs refs;
    private final RemoteServices remote;
    private final Numbers numbers;
    private final AdjustmentService adjustments;
    private final CountPlan.Repository plans;
    private final CountTask.Repository tasks;
    private final CountObservation.Repository observations;
    private final CountVariance.Repository variances;
    private final StockBalance.Repository balances;
    private final InventoryLot.Repository lots;
    private final AdjustmentRequest.Repository adjustmentRequests;
    private final InventoryLedger.Repository ledgerLines;
    private final ChangeRecorder recorder;

    public CountService(CommandRunner runner, StockLedger ledger, StockViews views, InventoryRefs refs, RemoteServices remote, Numbers numbers,
                        AdjustmentService adjustments, CountPlan.Repository plans, CountTask.Repository tasks,
                        CountObservation.Repository observations, CountVariance.Repository variances, StockBalance.Repository balances,
                        InventoryLot.Repository lots, AdjustmentRequest.Repository adjustmentRequests, InventoryLedger.Repository ledgerLines, ChangeRecorder recorder) {
        this.runner = runner;
        this.ledger = ledger;
        this.views = views;
        this.refs = refs;
        this.remote = remote;
        this.numbers = numbers;
        this.adjustments = adjustments;
        this.plans = plans;
        this.tasks = tasks;
        this.observations = observations;
        this.variances = variances;
        this.balances = balances;
        this.lots = lots;
        this.adjustmentRequests = adjustmentRequests;
        this.ledgerLines = ledgerLines;
        this.recorder = recorder;
    }

    public CommandRunner.Result plan(String tenant, CountPlanRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.SUPERVISE, "count-plan", idempotencyKey, source, null, r, ctx -> {
            String t = ctx.tenantId();
            String facility = InventoryRefs.norm(r.facilityCode());
            String type = InventoryRefs.norm(r.countType());
            if (!CountPlan.TYPES.contains(type)) {
                throw new ApiException.BusinessRule("INVALID_COUNT_TYPE", "countType must be one of " + CountPlan.TYPES);
            }
            remote.requireActive(t, List.of(Ref.facility(facility, "facilityCode")));
            String item = InventoryRefs.norm(r.itemCode());
            if (item != null) {
                remote.item(t, item);
            }
            Set<String> locations = new LinkedHashSet<>();
            for (String code : r.locationCodes()) {
                RemoteServices.LocationInfo loc = remote.location(t, facility, code.trim(), false, "locationCodes");
                if (!locations.add(loc.barcode())) {
                    throw new ApiException.BusinessRule("DUPLICATE_LOCATION", "locationCodes: " + loc.barcode() + " is listed twice");
                }
            }
            CountPlan p = new CountPlan(t, facility, numbers.next("CNT"), type,
                    r.scheduledAt() == null ? ctx.now() : r.scheduledAt());
            p.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            plans.saveAndFlush(p);
            for (String loc : locations) {
                CountTask task = new CountTask(t, p.getId(), loc, item);
                task.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                tasks.save(task);
            }
            recordPlan(ctx, p, "CountPlanCreated", BusinessAudit.Operation.CREATE, "counts.planned", null, Map.of("locations", locations.size()));
            return p.getId();
        });
    }

    public long release(String tenant, String number) {
        return runner.decide(tenant, Permission.SUPERVISE, number, null, ctx -> {
            CountPlan p = plan(ctx.tenantId(), number);
            transition(p, CountPlan.Status.PLANNED, "released");
            p.setStatus(CountPlan.Status.RELEASED);
            touch(ctx, p);
            recordPlan(ctx, p, "CountPlanReleased", BusinessAudit.Operation.UPDATE, "counts.released", null, Map.of());
            return p.getId();
        });
    }

    public long cancel(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.SUPERVISE, number, comment, ctx -> {
            CountPlan p = plan(ctx.tenantId(), number);
            if (p.getStatus() != CountPlan.Status.PLANNED && p.getStatus() != CountPlan.Status.RELEASED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Count " + number + " is " + p.getStatus());
            }
            for (CountTask task : tasks.findByTenantIdAndPlanIdOrderById(ctx.tenantId(), p.getId())) {
                if (task.getStatus() != CountTask.Status.COUNTED) {
                    task.setStatus(CountTask.Status.CANCELLED);
                    task.touch(ctx.who(), ctx.now());
                }
            }
            p.setStatus(CountPlan.Status.CANCELLED);
            touch(ctx, p);
            recordPlan(ctx, p, "CountPlanCancelled", BusinessAudit.Operation.UPDATE, "counts.cancelled", comment, Map.of());
            return p.getId();
        });
    }

    /**
     * Closes a released count once every task is counted (or cancelled). Stock the system holds at a counted
     * location that nobody reported is recorded as counted zero, so it shows up as a variance.
     */
    public long close(String tenant, String number) {
        return runner.decide(tenant, Permission.SUPERVISE, number, null, ctx -> {
            String t = ctx.tenantId();
            CountPlan p = plan(t, number);
            transition(p, CountPlan.Status.RELEASED, "closed");
            long open = tasks.countByTenantIdAndPlanIdAndStatusIn(t, p.getId(), List.of(CountTask.Status.OPEN, CountTask.Status.RECOUNT));
            if (open > 0) {
                throw new ApiException.BusinessRule("TASKS_OPEN", open + " location(s) of count " + number + " are not counted yet");
            }
            int missing = 0;
            for (CountTask task : tasks.findByTenantIdAndPlanIdOrderById(t, p.getId())) {
                if (task.getStatus() != CountTask.Status.COUNTED) {
                    continue;
                }
                Set<Long> seen = new HashSet<>();
                observations.findByTenantIdAndCountTaskIdOrderById(t, task.getId()).forEach(o -> seen.add(o.getBalanceId()));
                for (StockBalance b : balances.findByTenantIdAndFacilityRefAndLocationRef(t, p.getFacilityRef(), task.getLocationRef())) {
                    if (b.getOnHand().signum() > 0 && !seen.contains(b.getId()) && (task.getItemRef() == null || task.getItemRef().equals(b.getItemRef()))) {
                        observe(ctx, task, b, BigDecimal.ZERO, 1);
                        missing++;
                    }
                }
            }
            p.setStatus(CountPlan.Status.CLOSED);
            touch(ctx, p);
            recordPlan(ctx, p, "CountPlanClosed", BusinessAudit.Operation.UPDATE, "counts.closed", null, Map.of("notFound", missing));
            return p.getId();
        });
    }

    /** One counted line at a task's location. Returns the observation's id. */
    public CommandRunner.Result observe(String tenant, long taskId, ObservationRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.HANDLE_STOCK, "count-observation:" + taskId, idempotencyKey, source, "TASK " + taskId, r, ctx -> {
            String t = ctx.tenantId();
            CountTask task = tasks.findByTenantIdAndId(t, taskId).orElseThrow(() -> new ApiException.NotFound("Count task", taskId));
            CountPlan p = plans.findById(task.getPlanId()).orElseThrow();
            if (p.getStatus() != CountPlan.Status.RELEASED) {
                throw new ApiException.Conflict("COUNT_NOT_RELEASED", "Count " + p.getPlanNumber() + " is " + p.getStatus() + "; counts are recorded while it is RELEASED");
            }
            if (task.getStatus() == CountTask.Status.CANCELLED) {
                throw new ApiException.Conflict("TASK_CANCELLED", "Count task " + taskId + " is cancelled");
            }
            String item = InventoryRefs.norm(r.itemCode());
            if (task.getItemRef() != null && !task.getItemRef().equals(item)) {
                throw new ApiException.BusinessRule("ITEM_NOT_IN_TASK", "itemCode: this task counts " + task.getItemRef() + " only");
            }
            InventoryOwner owner = refs.owner(t, r.ownerCode(), "ownerCode");
            StockStatus status = refs.activeStatus(t, r.statusCode(), "statusCode");
            RemoteServices.ItemInfo info = remote.item(t, item);
            Long lotId = null;
            String lotCode = InventoryRefs.trim(r.lotCode());
            if (lotCode != null) {
                lotId = lots.findByTenantIdAndOwnerIdAndItemRefAndLotCode(t, owner.getId(), item, lotCode)
                        .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_LOT", "lotCode: no lot " + lotCode + " of " + item
                                + "; register the lot first")).getId();
            } else if (info.lotControlled()) {
                throw new ApiException.BusinessRule("LOT_REQUIRED", "lotCode: " + item + " is lot controlled; count per lot");
            }
            Long huId = null;
            if (InventoryRefs.trim(r.lpn()) != null) {
                HandlingUnit hu = refs.activeUnit(t, p.getFacilityRef(), r.lpn().trim(), "lpn");
                if (!task.getLocationRef().equals(hu.getLocationRef())) {
                    throw new ApiException.BusinessRule("HANDLING_UNIT_ELSEWHERE", "lpn: unit " + hu.getLpn() + " is recorded at " + hu.getLocationRef());
                }
                huId = hu.getId();
            }
            if (r.quantity().stripTrailingZeros().scale() > 0 && info.serialControlled()) {
                throw new ApiException.BusinessRule("SERIALIZED_QUANTITY_NOT_WHOLE", "quantity: serial-numbered stock is counted in whole units");
            }
            String uom = info.known() && info.baseUom() != null ? info.baseUom() : null;
            StockKey key = new StockKey(p.getFacilityRef(), owner.getId(), item, task.getLocationRef(), huId, lotId, status.getId());
            if (uom == null) {
                uom = balances.findByTenantIdAndStockKey(t, key.hash()).map(StockBalance::getBaseUom)
                        .orElseThrow(() -> new ApiException.Unavailable("ITEM_SERVICE_UNAVAILABLE", "The item's base unit could not be looked up"));
            }
            StockBalance b = balances.findById(ledger.balanceId(t, key, uom)).orElseThrow();
            int round = 1 + (int) observations.findByTenantIdAndCountTaskIdOrderById(t, task.getId()).stream()
                    .filter(o -> o.getBalanceId().equals(b.getId())).count();
            CountObservation o = observe(ctx, task, b, r.quantity(), round);
            task.setStatus(CountTask.Status.COUNTED);
            task.touch(ctx.who(), ctx.now());
            tasks.saveAndFlush(task);
            return o.getId();
        });
    }

    private CountObservation observe(CommandRunner.Ctx ctx, CountTask task, StockBalance b, BigDecimal qty, int round) {
        String t = ctx.tenantId();
        List<Long> earlier = observations.findByTenantIdAndCountTaskIdOrderById(t, task.getId()).stream()
                .filter(o -> o.getBalanceId().equals(b.getId())).map(CountObservation::getId).toList();
        if (!earlier.isEmpty()) {
            for (CountVariance v : variances.findByTenantIdAndObservationIdIn(t, earlier)) {
                if (v.getStatus() == CountVariance.Status.OPEN || v.getStatus() == CountVariance.Status.REJECTED) {
                    v.setStatus(CountVariance.Status.SUPERSEDED);
                    v.touch(ctx.who(), ctx.now());
                }
            }
        }
        CountObservation o = new CountObservation(t, task.getId(), b.getId(), b.getItemRef(), b.getOwnerId(), round, qty, ctx.who(), ctx.now());
        o.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        observations.saveAndFlush(o);
        CountVariance v = new CountVariance(t, o.getId(), b.getOnHand(), qty);
        v.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        variances.saveAndFlush(v);
        if (v.getStatus() == CountVariance.Status.OPEN) {
            Map<String, Object> data = varianceData(v, o, task, b);
            recorder.recordStock(t, "COUNT_VARIANCE", v.getId(), String.valueOf(v.getId()), "CountVariance", v.version(), "CountVarianceRecorded",
                    BusinessAudit.Operation.CREATE, "counts.variance", v.getStatus().name(), Map.of("variance", StockViews.q(v.getVarianceQty())),
                    null, data);
        }
        return o;
    }

    /**
     * Accepting a variance asks for the adjustment that corrects the counted difference, no more: goods received or
     * shipped after the count are real and stay on the books. When the balance itself was corrected after the count, the
     * difference may be corrected already, so the count is out of date and only a recount can tell. Returns the variance id.
     */
    public long accept(String tenant, long varianceId, String comment) {
        return runner.decide(tenant, Permission.SUPERVISE, "VAR " + varianceId, comment, ctx -> {
            CountVariance v = openVariance(ctx.tenantId(), varianceId);
            CountObservation o = observations.findById(v.getObservationId()).orElseThrow();
            StockBalance b = balances.findById(o.getBalanceId()).orElseThrow();
            if (ledgerLines.countAdjustedSince(ctx.tenantId(), b.getId(), o.getCountedAt()) > 0) {
                throw new ApiException.Conflict("CORRECTED_SINCE_COUNT", "The stock was corrected after this count, so the counted difference "
                        + "may be fixed already. Ask for a recount instead");
            }
            BigDecimal moved = b.getOnHand().subtract(v.getSystemQty());
            AdjustmentRequest a = adjustments.create(ctx, b, v.getVarianceQty(), "COUNT_VARIANCE", "count variance #" + v.getId()
                    + (moved.signum() == 0 ? "" : " (stock moved by " + StockLedger.plain(moved) + " since the count; only the counted difference is corrected)"));
            v.setStatus(CountVariance.Status.ACCEPTED);
            v.setAdjustmentId(a.getId());
            v.touch(ctx.who(), ctx.now());
            variances.saveAndFlush(v);
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("status", "ACCEPTED");
            h.put("adjustment", a.getAdjustmentNumber());
            CountTask task = tasks.findById(o.getCountTaskId()).orElseThrow();
            recorder.recordStock(ctx.tenantId(), "COUNT_VARIANCE", v.getId(), String.valueOf(v.getId()), "CountVariance", v.version(),
                    "CountVarianceAccepted", BusinessAudit.Operation.APPROVE, "counts.variance-accepted", "ACCEPTED", h, comment,
                    varianceData(v, o, task, b));
            return v.getId();
        });
    }

    /** Rejecting a variance sends the location back for a recount (while the count is still released). */
    public long reject(String tenant, long varianceId, String comment) {
        return runner.decide(tenant, Permission.SUPERVISE, "VAR " + varianceId, comment, ctx -> {
            CountVariance v = openVariance(ctx.tenantId(), varianceId);
            CountObservation o = observations.findById(v.getObservationId()).orElseThrow();
            CountTask task = tasks.findById(o.getCountTaskId()).orElseThrow();
            CountPlan p = plans.findById(task.getPlanId()).orElseThrow();
            v.setStatus(CountVariance.Status.REJECTED);
            v.touch(ctx.who(), ctx.now());
            variances.saveAndFlush(v);
            boolean recount = p.getStatus() == CountPlan.Status.RELEASED;
            if (recount) {
                task.setStatus(CountTask.Status.RECOUNT);
                task.touch(ctx.who(), ctx.now());
                tasks.saveAndFlush(task);
            }
            recorder.recordStock(ctx.tenantId(), "COUNT_VARIANCE", v.getId(), String.valueOf(v.getId()), "CountVariance", v.version(),
                    "CountVarianceRejected", BusinessAudit.Operation.REJECT, "counts.variance-rejected", "REJECTED",
                    Map.of("status", "REJECTED", "recount", recount), comment,
                    varianceData(v, o, task, balances.findById(o.getBalanceId()).orElseThrow()));
            return v.getId();
        });
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> varianceData(CountVariance v, CountObservation o, CountTask task, StockBalance b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("varianceId", v.getId());
        m.put("countTaskId", task.getId());
        m.put("locationCode", task.getLocationRef());
        m.put("round", o.getCountRound());
        m.put("balance", views.balance(b));
        m.put("systemQty", StockViews.q(v.getSystemQty()));
        m.put("observedQty", StockViews.q(v.getObservedQty()));
        m.put("varianceQty", StockViews.q(v.getVarianceQty()));
        m.put("status", v.getStatus().name());
        return m;
    }

    private CountVariance openVariance(String tenantId, long id) {
        CountVariance v = variances.findByTenantIdAndId(tenantId, id).orElseThrow(() -> new ApiException.NotFound("Count variance", id));
        if (v.getStatus() != CountVariance.Status.OPEN) {
            throw new ApiException.Conflict("INVALID_TRANSITION", "Count variance " + id + " is " + v.getStatus());
        }
        return v;
    }

    private CountPlan plan(String tenantId, String number) {
        return plans.findByTenantIdAndPlanNumber(tenantId, number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Count plan", number));
    }

    private static void transition(CountPlan p, CountPlan.Status from, String verb) {
        if (p.getStatus() != from) {
            throw new ApiException.Conflict("INVALID_TRANSITION", "Count " + p.getPlanNumber() + " is " + p.getStatus() + "; only a "
                    + from + " count can be " + verb);
        }
    }

    private void touch(CommandRunner.Ctx ctx, CountPlan p) {
        p.touch(ctx.who(), ctx.now());
        plans.saveAndFlush(p);
    }

    private void recordPlan(CommandRunner.Ctx ctx, CountPlan p, String event, BusinessAudit.Operation op, String action, String comment,
                            Map<String, Object> extra) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("planNumber", p.getPlanNumber());
        data.put("facilityCode", p.getFacilityRef());
        data.put("countType", p.getCountType());
        data.put("status", p.getStatus().name());
        data.put("scheduledAt", p.getScheduledAt());
        data.putAll(extra);
        recorder.recordStock(ctx.tenantId(), "COUNT_PLAN", p.getId(), p.getPlanNumber(), "CountPlan", p.version(), event, op, action,
                p.getStatus().name(), Map.of("status", p.getStatus().name()), comment, data);
    }
}
