package com.rollingstone.scm.inventory.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.inventory.catalog.handlers.InventoryRefs;
import com.rollingstone.scm.inventory.change.BusinessAudit;
import com.rollingstone.scm.inventory.change.ChangeRecorder;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.engine.StockRequests.RecallCloseRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.RecallRequest;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.InventoryLot;
import com.rollingstone.scm.inventory.model.InventoryOwner;
import com.rollingstone.scm.inventory.stock.HoldRelease;
import com.rollingstone.scm.inventory.stock.InventoryCommand;
import com.rollingstone.scm.inventory.stock.InventoryHold;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.stock.RecallBalance;
import com.rollingstone.scm.inventory.stock.RecallCase;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Recalls. Opening one blocks, with a RECALL hold, every free unit of the item (or of one lot of it) the owner has,
 * in every facility, and reports what is already reserved for orders so those can be stopped. While it is open,
 * receipts of the recalled stock into an allocatable status are refused. A second person lifts it (the holds are
 * released) or closes it: SCRAP and RETURN_TO_SUPPLIER take the held units off hand, KEEP_HELD leaves them blocked.
 */
@Service
public class RecallService {

    static final List<String> DISPOSITIONS = List.of("SCRAP", "RETURN_TO_SUPPLIER", "KEEP_HELD");

    private final CommandRunner runner;
    private final StockLedger ledger;
    private final StockViews views;
    private final InventoryRefs refs;
    private final Numbers numbers;
    private final QualityService quality;
    private final SerialRules serials;
    private final UnitTracker unitTracker;
    private final RecallCase.Repository recalls;
    private final RecallBalance.Repository recallBalances;
    private final InventoryHold.Repository holds;
    private final HoldRelease.Repository releases;
    private final StockBalance.Repository balances;
    private final InventoryLot.Repository lots;
    private final ChangeRecorder recorder;

    public RecallService(CommandRunner runner, StockLedger ledger, StockViews views, InventoryRefs refs, Numbers numbers, QualityService quality,
                         SerialRules serials, UnitTracker unitTracker, RecallCase.Repository recalls, RecallBalance.Repository recallBalances,
                         InventoryHold.Repository holds, HoldRelease.Repository releases, StockBalance.Repository balances,
                         InventoryLot.Repository lots, ChangeRecorder recorder) {
        this.runner = runner;
        this.ledger = ledger;
        this.views = views;
        this.refs = refs;
        this.numbers = numbers;
        this.quality = quality;
        this.serials = serials;
        this.unitTracker = unitTracker;
        this.recalls = recalls;
        this.recallBalances = recallBalances;
        this.holds = holds;
        this.releases = releases;
        this.balances = balances;
        this.lots = lots;
        this.recorder = recorder;
    }

    public CommandRunner.Result open(String tenant, RecallRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.RECALL, "recall", idempotencyKey, source, null, r, ctx -> {
            String t = ctx.tenantId();
            InventoryOwner owner = refs.owner(t, r.ownerCode(), "ownerCode");
            String item = InventoryRefs.norm(r.itemCode());
            InventoryLot lot = null;
            if (InventoryRefs.trim(r.lotCode()) != null) {
                lot = lots.findByTenantIdAndOwnerIdAndItemRefAndLotCode(t, owner.getId(), item, r.lotCode().trim())
                        .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_LOT", "lotCode: no lot " + r.lotCode() + " of " + item));
            }
            Long lotId = lot == null ? null : lot.getId();
            for (RecallCase other : recalls.findByTenantIdAndOwnerIdAndItemRefAndStatus(t, owner.getId(), item, RecallCase.Status.OPEN)) {
                if (other.getLotId() == null || other.getLotId().equals(lotId)) {
                    throw new ApiException.Conflict("RECALL_OPEN", "Recall " + other.getRecallNumber() + " already covers this stock");
                }
            }
            RecallCase rc = new RecallCase(t, numbers.next("RCL"), owner.getId(), item, lotId, ctx.now());
            rc.setStatus(RecallCase.Status.OPEN);
            rc.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            recalls.saveAndFlush(rc);
            List<StockBalance> affected = balances.findByTenantIdAndOwnerIdAndItemRef(t, owner.getId(), item).stream()
                    .filter(b -> b.getOnHand().signum() > 0 && (lotId == null || lotId.equals(b.getLotId()))).toList();
            List<StockBalance> locked = ledger.lock(t, affected.stream().map(StockBalance::getId).toList());
            String reason = InventoryRefs.norm(r.reasonCode());
            BigDecimal heldTotal = BigDecimal.ZERO;
            BigDecimal reservedTotal = BigDecimal.ZERO;
            List<Map<String, Object>> reserved = new ArrayList<>();
            for (StockBalance b : locked) {
                BigDecimal free = b.available();
                if (b.getAllocated().signum() > 0) {
                    reservedTotal = reservedTotal.add(b.getAllocated());
                    reserved.add(Map.of("balanceId", b.getId(), "facilityCode", b.getFacilityRef(), "locationCode", b.getLocationRef(),
                            "allocated", StockViews.q(b.getAllocated())));
                }
                if (free.signum() > 0) {
                    InventoryHold h = quality.place(ctx, b, "RECALL", reason, free, null, Map.of("recallNumber", rc.getRecallNumber()));
                    RecallBalance rb = new RecallBalance(t, rc.getId(), b.getId(), h.getId(), free);
                    rb.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                    recallBalances.save(rb);
                    heldTotal = heldTotal.add(free);
                }
            }
            Map<String, Object> data = data(rc);
            data.put("reasonCode", reason);
            data.put("held", StockViews.q(heldTotal));
            data.put("reservedNotHeld", StockViews.q(reservedTotal));
            data.put("reservedBalances", reserved);
            recorder.recordStock(t, "RECALL", rc.getId(), rc.getRecallNumber(), "RecallCase", rc.version(), "RecallOpened",
                    BusinessAudit.Operation.CREATE, "recalls.opened", "OPEN",
                    Map.of("held", StockViews.q(heldTotal), "reservedNotHeld", StockViews.q(reservedTotal)), null, data);
            return rc.getId();
        });
    }

    /** Lifts the recall: the stock was fine after all. Its holds are released (by someone other than who opened it). */
    public long lift(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.RECALL, number, comment, ctx -> {
            RecallCase rc = openCase(ctx, number);
            BigDecimal released = BigDecimal.ZERO;
            for (InventoryHold h : activeHolds(ctx.tenantId(), rc)) {
                released = released.add(h.remaining());
                quality.releaseHold(ctx, h, null, "RECALL_LIFTED", ctx.actor(), Map.of("recallNumber", rc.getRecallNumber()));
            }
            rc.setStatus(RecallCase.Status.LIFTED);
            rc.touch(ctx.who(), ctx.now());
            recalls.saveAndFlush(rc);
            recorder.recordStock(ctx.tenantId(), "RECALL", rc.getId(), rc.getRecallNumber(), "RecallCase", rc.version(), "RecallLifted",
                    BusinessAudit.Operation.UPDATE, "recalls.lifted", "LIFTED", Map.of("released", StockViews.q(released)), comment, data(rc));
            return rc.getId();
        });
    }

    /** Closes the recall with a disposition for the held stock. */
    public long close(String tenant, String number, RecallCloseRequest r) {
        String disposition = InventoryRefs.norm(r.disposition());
        if (!DISPOSITIONS.contains(disposition)) {
            throw new ApiException.BusinessRule("INVALID_DISPOSITION", "disposition must be one of " + DISPOSITIONS);
        }
        return runner.decide(tenant, Permission.RECALL, number, r, ctx -> {
            RecallCase rc = openCase(ctx, number);
            BigDecimal removed = BigDecimal.ZERO;
            String txNumber = null;
            if (!"KEEP_HELD".equals(disposition)) {
                List<InventoryHold> open = activeHolds(ctx.tenantId(), rc);
                if (!open.isEmpty()) {
                    java.util.Map<Long, StockBalance> locked = new java.util.HashMap<>();
                    ledger.lock(ctx.tenantId(), open.stream().map(InventoryHold::getBalanceId).toList()).forEach(b -> locked.put(b.getId(), b));
                    for (StockBalance b : locked.values()) {
                        if (serials.serialized(b)) {
                            throw new ApiException.BusinessRule("SERIALIZED_WRITE_OFF", "Balance #" + b.getId() + " is serial numbered; issue the named "
                                    + "units, then close the recall with KEEP_HELD");
                        }
                    }
                    List<StockLedger.Line> lines = new ArrayList<>();
                    for (InventoryHold h : open) {
                        BigDecimal q = h.remaining();
                        lines.add(new StockLedger.Line(locked.get(h.getBalanceId()), q.negate(), BigDecimal.ZERO, q.negate()));
                        removed = removed.add(q);
                    }
                    InventoryCommand command = ledger.command(ctx.tenantId(), "ADJUST", "API", rc.getRecallNumber() + "/" + disposition,
                            com.rollingstone.scm.inventory.common.json.JsonSupport.sha256(rc.getRecallNumber() + disposition));
                    StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.ADJUST, "RECALL_" + disposition, null, lines);
                    txNumber = p.transaction().getTransactionNumber();
                    for (InventoryHold h : open) {
                        BigDecimal q = h.remaining();
                        h.release(q);
                        h.touch(ctx.who(), ctx.now());
                        HoldRelease rel = new HoldRelease(ctx.tenantId(), h.getId(), p.transaction().getId(), q, "RECALL_" + disposition, ctx.who());
                        rel.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                        releases.save(rel);
                    }
                    holds.saveAllAndFlush(open);
                    for (StockBalance b : locked.values()) {
                        unitTracker.refresh(ctx.tenantId(), b.getHuId(), ctx.who(), ctx.now());
                    }
                    InventoryTransaction tx = p.transaction();
                    recorder.recordStock(ctx.tenantId(), "INVENTORY_TRANSACTION", tx.getId(), tx.getTransactionNumber(), "InventoryTransaction", 0,
                            tx.type().event(), BusinessAudit.Operation.CREATE, "adjust", "POSTED",
                            Map.of("writtenOff", StockViews.q(removed), "recall", rc.getRecallNumber()), r.comment(),
                            views.posting(p, Map.of("recallNumber", rc.getRecallNumber(), "disposition", disposition)));
                }
            }
            rc.setStatus(RecallCase.Status.CLOSED);
            rc.touch(ctx.who(), ctx.now());
            recalls.saveAndFlush(rc);
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("disposition", disposition);
            h.put("removed", StockViews.q(removed));
            if (txNumber != null) {
                h.put("transaction", txNumber);
            }
            Map<String, Object> data = data(rc);
            data.putAll(h);
            recorder.recordStock(ctx.tenantId(), "RECALL", rc.getId(), rc.getRecallNumber(), "RecallCase", rc.version(), "RecallClosed",
                    BusinessAudit.Operation.UPDATE, "recalls.closed", "CLOSED", h, r.comment(), data);
            return rc.getId();
        });
    }

    private List<InventoryHold> activeHolds(String t, RecallCase rc) {
        List<InventoryHold> list = new ArrayList<>();
        for (RecallBalance rb : recallBalances.findByTenantIdAndRecallIdOrderById(t, rc.getId())) {
            holds.findById(rb.getHoldId()).filter(h -> h.getStatus() != InventoryHold.Status.RELEASED).ifPresent(list::add);
        }
        return list;
    }

    private RecallCase openCase(CommandRunner.Ctx ctx, String number) {
        RecallCase rc = recalls.findByTenantIdAndRecallNumber(ctx.tenantId(), number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Recall", number));
        if (rc.getStatus() != RecallCase.Status.OPEN) {
            throw new ApiException.Conflict("INVALID_TRANSITION", "Recall " + rc.getRecallNumber() + " is " + rc.getStatus());
        }
        if (ctx.actor().wrote(rc.getCreatedBy())) {
            throw new ApiException.Forbidden("FOUR_EYES_REQUIRED", "You opened recall " + rc.getRecallNumber() + "; someone else must lift or close it");
        }
        return rc;
    }

    private Map<String, Object> data(RecallCase rc) {
        InventoryRefs.Names n = views.names();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("recallNumber", rc.getRecallNumber());
        m.put("ownerCode", n.owner(rc.getOwnerId()));
        m.put("itemCode", rc.getItemRef());
        m.put("lotCode", n.lotCode(rc.getLotId()));
        m.put("status", rc.getStatus().name());
        m.put("initiatedAt", rc.getInitiatedAt());
        return m;
    }
}
