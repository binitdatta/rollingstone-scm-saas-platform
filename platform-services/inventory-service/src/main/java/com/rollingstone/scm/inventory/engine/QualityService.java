package com.rollingstone.scm.inventory.engine;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.inventory.catalog.handlers.InventoryRefs;
import com.rollingstone.scm.inventory.change.BusinessAudit;
import com.rollingstone.scm.inventory.change.ChangeRecorder;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Actor;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.engine.StockRequests.HoldReleaseRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.HoldRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.ScrapReturnedRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.StatusChangeRequest;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.StockStatus;
import com.rollingstone.scm.inventory.stock.HoldRelease;
import com.rollingstone.scm.inventory.stock.InventoryCommand;
import com.rollingstone.scm.inventory.stock.InventoryHold;
import com.rollingstone.scm.inventory.model.InventoryLot;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.stock.RecallCase;
import com.rollingstone.scm.inventory.stock.SerialStock;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Blocking and re-grading stock. A hold blocks part of a balance (free -> held) without moving it; releasing gives
 * it back. Quality and recall holds are released by a second person - not the one who placed them. Recall holds are
 * placed and lifted only through a recall. A status change re-grades free stock into another status (a new balance
 * with the same identity and the new status).
 *
 * <p>Customer returns arrive in status {@value #RETURNED}. order-management-service grades them over the trusted path:
 * into another status, or off hand when they are scrapped. It may touch no other stock, and returned goods become
 * sellable again only when their lot has not expired and is not recalled.</p>
 */
@Service
public class QualityService {

    /** Stock status of goods a customer sent back, until somebody has graded them. */
    public static final String RETURNED = "RETURNED";

    private final CommandRunner runner;
    private final StockLedger ledger;
    private final StockViews views;
    private final InventoryRefs refs;
    private final SerialRules serials;
    private final Numbers numbers;
    private final InventoryHold.Repository holds;
    private final HoldRelease.Repository releases;
    private final StockBalance.Repository balances;
    private final ChangeRecorder recorder;
    private final InventoryLot.Repository lots;
    private final RecallCase.Repository recalls;
    private final UnitTracker unitTracker;

    public QualityService(CommandRunner runner, StockLedger ledger, StockViews views, InventoryRefs refs, SerialRules serials, Numbers numbers,
                          InventoryHold.Repository holds, HoldRelease.Repository releases, StockBalance.Repository balances,
                          ChangeRecorder recorder, InventoryLot.Repository lots, RecallCase.Repository recalls, UnitTracker unitTracker) {
        this.lots = lots;
        this.recalls = recalls;
        this.unitTracker = unitTracker;
        this.runner = runner;
        this.ledger = ledger;
        this.views = views;
        this.refs = refs;
        this.serials = serials;
        this.numbers = numbers;
        this.holds = holds;
        this.releases = releases;
        this.balances = balances;
        this.recorder = recorder;
    }

    /** Returns the hold's id. */
    public CommandRunner.Result hold(String tenant, HoldRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.HOLD, "hold", idempotencyKey, source, null, r, ctx -> {
            String type = InventoryRefs.norm(r.holdType());
            if (!InventoryHold.TYPES.contains(type)) {
                throw new ApiException.BusinessRule("INVALID_HOLD_TYPE", "holdType must be one of " + InventoryHold.TYPES);
            }
            if ("RECALL".equals(type)) {
                throw new ApiException.BusinessRule("USE_RECALL", "RECALL holds are placed by opening a recall (POST /api/v1/recalls)");
            }
            if (r.expiresAt() != null && !r.expiresAt().isAfter(ctx.now())) {
                throw new ApiException.BusinessRule("EXPIRES_IN_PAST", "expiresAt must be in the future");
            }
            StockBalance b = ledger.lock(ctx.tenantId(), r.balanceId());
            BigDecimal qty = r.quantity() == null ? b.available() : r.quantity();
            if (qty.signum() <= 0) {
                throw new ApiException.BusinessRule("NOTHING_AVAILABLE", "balance #" + b.getId() + " has nothing available to hold");
            }
            return place(ctx, b, type, InventoryRefs.norm(r.reasonCode()), qty, r.expiresAt(), null).getId();
        });
    }

    /** Places a hold on a locked balance (also used by recalls). */
    InventoryHold place(CommandRunner.Ctx ctx, StockBalance b, String type, String reason, BigDecimal qty, java.time.Instant expiresAt,
                        Map<String, Object> extra) {
        MovementService.requireFree(b, qty);
        InventoryHold h = new InventoryHold(ctx.tenantId(), b.getId(), numbers.next("HLD"), type, reason, qty, expiresAt);
        h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        holds.saveAndFlush(h);
        InventoryCommand command = ctx.command("HOLD");
        StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.HOLD, reason, null, List.of(StockLedger.Line.held(b, qty)));
        Map<String, Object> context = holdContext(h);
        if (extra != null) {
            context.putAll(extra);
        }
        recorder.recordStock(ctx.tenantId(), "HOLD", h.getId(), h.getHoldNumber(), "InventoryHold", h.version(), InventoryTransaction.Type.HOLD.event(),
                BusinessAudit.Operation.CREATE, "holds.placed", h.getStatus().name(),
                Map.of("held", StockViews.q(qty), "type", type, "transaction", p.transaction().getTransactionNumber()), null, views.posting(p, context));
        return h;
    }

    /** Returns the hold's id. */
    public CommandRunner.Result release(String tenant, String number, HoldReleaseRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.HOLD, "hold-release:" + number, idempotencyKey, source, number, r, ctx -> {
            InventoryHold h = hold(ctx.tenantId(), number);
            if ("RECALL".equals(h.getHoldType())) {
                throw new ApiException.BusinessRule("USE_RECALL", "Hold " + number + " belongs to a recall; lift or close the recall instead");
            }
            releaseHold(ctx, h, r.quantity(), InventoryRefs.norm(r.reasonCode()), ctx.actor(), Map.of());
            return h.getId();
        });
    }

    /** Releases (part of) a hold on behalf of {@code actor}; enforces four eyes for QUALITY and RECALL holds. */
    void releaseHold(CommandRunner.Ctx ctx, InventoryHold h, BigDecimal quantity, String reason, Actor actor, Map<String, Object> extra) {
        if (h.getStatus() == InventoryHold.Status.RELEASED) {
            throw new ApiException.Conflict("HOLD_RELEASED", "Hold " + h.getHoldNumber() + " is already released");
        }
        if (h.needsSecondPerson() && actor != Actor.SYSTEM && actor.wrote(h.getCreatedBy())) {
            throw new ApiException.Forbidden("FOUR_EYES_REQUIRED", h.getHoldType() + " hold " + h.getHoldNumber()
                    + " must be released by someone other than the person who placed it");
        }
        BigDecimal qty = quantity == null ? h.remaining() : quantity;
        if (qty.compareTo(h.remaining()) > 0) {
            throw new ApiException.BusinessRule("OVER_RELEASE", "quantity: only " + StockLedger.plain(h.remaining()) + " of hold "
                    + h.getHoldNumber() + " is still held");
        }
        StockBalance b = ledger.lock(ctx.tenantId(), h.getBalanceId());
        InventoryCommand command = ctx.command("RELEASE_HOLD");
        StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.RELEASE_HOLD, reason, null, List.of(StockLedger.Line.held(b, qty.negate())));
        h.release(qty);
        h.touch(ctx.who(), ctx.now());
        holds.saveAndFlush(h);
        HoldRelease rel = new HoldRelease(ctx.tenantId(), h.getId(), p.transaction().getId(), qty, reason, ctx.who());
        rel.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        releases.save(rel);
        Map<String, Object> context = holdContext(h);
        context.putAll(extra);
        recorder.recordStock(ctx.tenantId(), "HOLD", h.getId(), h.getHoldNumber(), "InventoryHold", h.version(),
                InventoryTransaction.Type.RELEASE_HOLD.event(), BusinessAudit.Operation.UPDATE, "holds.released", h.getStatus().name(),
                Map.of("released", StockViews.q(qty), "reason", reason, "transaction", p.transaction().getTransactionNumber()), null,
                views.posting(p, context));
    }

    /** Re-grades free stock. Returns the STATUS_CHANGE transaction's id. */
    public CommandRunner.Result changeStatus(String tenant, StatusChangeRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.HOLD, "status-change", idempotencyKey, source, null, r, ctx -> {
            String t = ctx.tenantId();
            StockStatus to = refs.activeStatus(t, r.toStatusCode(), "toStatusCode");
            StockBalance peek = balances.findByTenantIdAndId(t, r.balanceId()).orElseThrow(() -> new ApiException.NotFound("Stock balance", r.balanceId()));
            if (peek.getStatusId().equals(to.getId())) {
                throw new ApiException.BusinessRule("SAME_STATUS", "toStatusCode: the stock is already " + to.getStatusCode());
            }
            boolean returned = RETURNED.equals(views.names().status(peek.getStatusId()));
            requireReturnedForTrustedService(ctx, returned, peek);
            if (returned && to.isAllocatable()) {
                requireSellable(t, peek);
            }
            Long dstId = ledger.balanceId(t, MovementService.key(peek).withStatus(to.getId()), peek.getBaseUom());
            Map<Long, StockBalance> locked = new LinkedHashMap<>();
            ledger.lock(t, List.of(peek.getId(), dstId)).forEach(b -> locked.put(b.getId(), b));
            StockBalance src = locked.get(peek.getId());
            StockBalance dst = locked.get(dstId);
            MovementService.requireFree(src, r.quantity());
            String reason = InventoryRefs.norm(r.reasonCode());
            InventoryCommand command = ctx.command("STATUS_CHANGE");
            StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.STATUS_CHANGE, reason, null,
                    List.of(StockLedger.Line.onHand(src, r.quantity().negate()), StockLedger.Line.onHand(dst, r.quantity())));
            serials.transfer(src, dst, r.quantity(), r.serialNumbers(), null, ctx.who(), ctx.now());
            InventoryTransaction tx = p.transaction();
            String from = views.names().status(src.getStatusId());
            recorder.recordStock(t, "INVENTORY_TRANSACTION", tx.getId(), tx.getTransactionNumber(), "InventoryTransaction", 0, tx.type().event(),
                    BusinessAudit.Operation.CREATE, "status-change", "POSTED",
                    Map.of("quantity", StockViews.q(r.quantity()), "from", from, "to", to.getStatusCode()), null,
                    views.posting(p, Map.of("fromStatus", from, "toStatus", to.getStatusCode())));
            return tx.getId();
        });
    }

    /**
     * Returned goods that cannot be used any more leave the stock. Only order-management-service calls this, for a
     * disposition a person made there; people correct on hand with an adjustment, which a second person approves.
     * Returns the ADJUST transaction's id.
     */
    public CommandRunner.Result scrapReturned(String tenant, ScrapReturnedRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.HOLD, "scrap-returned", idempotencyKey, source, r.reference(), r, ctx -> {
            if (!ctx.actor().isIntegration()) {
                throw new ApiException.Forbidden("RETURNS_ONLY", "Returned goods are scrapped by grading them on their return in order management");
            }
            String t = ctx.tenantId();
            StockBalance peek = balances.findByTenantIdAndId(t, r.balanceId()).orElseThrow(() -> new ApiException.NotFound("Stock balance", r.balanceId()));
            requireReturnedForTrustedService(ctx, RETURNED.equals(views.names().status(peek.getStatusId())), peek);
            StockBalance b = ledger.lock(t, peek.getId());
            MovementService.requireFree(b, r.quantity());
            InventoryCommand command = ctx.command("ADJUST");
            StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.ADJUST, "RETURN_SCRAPPED", null,
                    List.of(StockLedger.Line.onHand(b, r.quantity().negate())));
            serials.transfer(b, null, r.quantity(), r.serialNumbers(), SerialStock.ADJUSTED_OUT, ctx.who(), ctx.now());
            unitTracker.refresh(t, b.getHuId(), ctx.who(), ctx.now());
            InventoryTransaction tx = p.transaction();
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("reference", r.reference());
            recorder.recordStock(t, "INVENTORY_TRANSACTION", tx.getId(), tx.getTransactionNumber(), "InventoryTransaction", 0, tx.type().event(),
                    BusinessAudit.Operation.CREATE, "scrap-returned", "POSTED", Map.of("scrapped", StockViews.q(r.quantity())), null,
                    views.posting(p, context));
            return tx.getId();
        });
    }

    private static void requireReturnedForTrustedService(CommandRunner.Ctx ctx, boolean returned, StockBalance b) {
        if (ctx.actor().isIntegration() && !returned) {
            throw new ApiException.Forbidden("INTEGRATION_NOT_ALLOWED", "A trusted service may grade " + RETURNED + " stock only; balance #" + b.getId()
                    + " is in another status");
        }
    }

    /** Returned goods go back on sale only when a customer may still get them: lot not expired, no open recall. */
    private void requireSellable(String t, StockBalance b) {
        InventoryLot lot = b.getLotId() == null ? null : lots.findById(b.getLotId()).orElseThrow();
        if (lot != null && lot.getExpiresOn() != null && lot.getExpiresOn().isBefore(java.time.LocalDate.now(java.time.ZoneOffset.UTC))) {
            throw new ApiException.BusinessRule("LOT_EXPIRED", "Lot " + lot.getLotCode() + " expired on " + lot.getExpiresOn()
                    + ": it cannot go back on sale");
        }
        for (RecallCase rc : recalls.findByTenantIdAndOwnerIdAndItemRefAndStatus(t, b.getOwnerId(), b.getItemRef(), RecallCase.Status.OPEN)) {
            if (rc.getLotId() == null || rc.getLotId().equals(b.getLotId())) {
                throw new ApiException.BusinessRule("RECALLED_STOCK", "Recall " + rc.getRecallNumber() + " is open for " + b.getItemRef()
                        + ": it cannot go back on sale");
            }
        }
        // a closed recall took out what was in stock then; what customers send back later is just as bad (LIFTED was a false alarm)
        for (RecallCase rc : recalls.findByTenantIdAndOwnerIdAndItemRefAndStatus(t, b.getOwnerId(), b.getItemRef(), RecallCase.Status.CLOSED)) {
            if (lot != null && (rc.getLotId() == null ? lot.getCreatedAt().isBefore(rc.getCreatedAt()) : rc.getLotId().equals(lot.getId()))) {
                throw new ApiException.BusinessRule("RECALLED_STOCK", "Lot " + lot.getLotCode() + " was recalled (" + rc.getRecallNumber()
                        + "): it cannot go back on sale");
            }
        }
    }

    private InventoryHold hold(String tenantId, String number) {
        return holds.findByTenantIdAndHoldNumber(tenantId, number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Hold", number));
    }

    private static Map<String, Object> holdContext(InventoryHold h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("holdNumber", h.getHoldNumber());
        m.put("holdType", h.getHoldType());
        m.put("reasonCode", h.getReasonCode());
        m.put("quantity", StockViews.q(h.getQuantity()));
        m.put("released", StockViews.q(h.getReleasedQty()));
        m.put("holdStatus", h.getStatus().name());
        m.put("expiresAt", h.getExpiresAt());
        return m;
    }
}
