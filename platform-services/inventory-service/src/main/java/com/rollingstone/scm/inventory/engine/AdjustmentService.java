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
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.engine.StockRequests.AdjustmentRequestBody;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.remote.RemoteServices;
import com.rollingstone.scm.inventory.stock.AdjustmentApproval;
import com.rollingstone.scm.inventory.stock.AdjustmentRequest;
import com.rollingstone.scm.inventory.stock.InventoryCommand;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Corrections of on hand. Anyone handling stock may ask (with a reason); a manager or controller other than the
 * requester approves, and only then is the ADJUST transaction posted. A write-off can only take free stock (release
 * reservations and holds first). Serial-numbered stock is not adjusted by quantity: issue or receive the named units.
 */
@Service
public class AdjustmentService {

    private final CommandRunner runner;
    private final StockLedger ledger;
    private final StockViews views;
    private final RemoteServices remote;
    private final SerialRules serials;
    private final UnitTracker unitTracker;
    private final Numbers numbers;
    private final AdjustmentRequest.Repository adjustments;
    private final AdjustmentApproval.Repository approvals;
    private final StockBalance.Repository balances;
    private final ChangeRecorder recorder;

    public AdjustmentService(CommandRunner runner, StockLedger ledger, StockViews views, RemoteServices remote, SerialRules serials,
                             UnitTracker unitTracker, Numbers numbers, AdjustmentRequest.Repository adjustments,
                             AdjustmentApproval.Repository approvals, StockBalance.Repository balances, ChangeRecorder recorder) {
        this.runner = runner;
        this.ledger = ledger;
        this.views = views;
        this.remote = remote;
        this.serials = serials;
        this.unitTracker = unitTracker;
        this.numbers = numbers;
        this.adjustments = adjustments;
        this.approvals = approvals;
        this.balances = balances;
        this.recorder = recorder;
    }

    public CommandRunner.Result request(String tenant, AdjustmentRequestBody r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.SUPERVISE, "adjust", idempotencyKey, source, null, r, ctx -> {
            StockBalance b = balances.findByTenantIdAndId(ctx.tenantId(), r.balanceId())
                    .orElseThrow(() -> new ApiException.NotFound("Stock balance", r.balanceId()));
            return create(ctx, b, r.quantityDelta(), InventoryRefs.norm(r.reasonCode()), null).getId();
        });
    }

    /** Opens an adjustment request (also from an accepted count variance). */
    AdjustmentRequest create(CommandRunner.Ctx ctx, StockBalance b, BigDecimal delta, String reason, String comment) {
        if (delta.signum() == 0) {
            throw new ApiException.BusinessRule("ZERO_ADJUSTMENT", "quantityDelta cannot be zero");
        }
        RemoteServices.ItemInfo info = remote.item(ctx.tenantId(), b.getItemRef());
        if (info.serialControlled() || serials.serialized(b)) {
            throw new ApiException.BusinessRule("SERIALIZED_ADJUSTMENT", b.getItemRef() + " is serial numbered; adjust it by receiving or "
                    + "issuing the named units, not by quantity");
        }
        if (delta.signum() < 0 && delta.negate().compareTo(b.available()) > 0) {
            throw new ApiException.BusinessRule("INSUFFICIENT_AVAILABLE", "quantityDelta: balance #" + b.getId() + " has only "
                    + StockLedger.plain(b.available()) + " free to write off; release reservations or holds first");
        }
        if (!adjustments.findByTenantIdAndBalanceIdAndStatus(ctx.tenantId(), b.getId(), AdjustmentRequest.Status.PENDING_APPROVAL).isEmpty()) {
            throw new ApiException.Conflict("ADJUSTMENT_PENDING", "balance #" + b.getId() + " already has an adjustment waiting for approval");
        }
        AdjustmentRequest a = new AdjustmentRequest(ctx.tenantId(), b.getId(), numbers.next("ADJ"), delta, reason, ctx.who());
        a.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        adjustments.saveAndFlush(a);
        record(ctx, a, "AdjustmentRequested", BusinessAudit.Operation.CREATE, "adjustments.requested", comment, null);
        return a;
    }

    public long approve(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.APPROVE_ADJUSTMENT, number, comment, ctx -> {
            AdjustmentRequest a = pending(ctx, number);
            StockBalance b = ledger.lock(ctx.tenantId(), a.getBalanceId());
            if (a.getQuantityDelta().signum() < 0 && a.getQuantityDelta().negate().compareTo(b.available()) > 0) {
                throw new ApiException.BusinessRule("INSUFFICIENT_AVAILABLE", "Balance #" + b.getId() + " has only " + StockLedger.plain(b.available())
                        + " free now; " + StockLedger.plain(a.getQuantityDelta().negate()) + " cannot be written off. Reject the request or release stock first");
            }
            InventoryCommand command = ledger.command(ctx.tenantId(), "ADJUST", "API", a.getAdjustmentNumber(),
                    com.rollingstone.scm.inventory.common.json.JsonSupport.sha256(a.getAdjustmentNumber()));
            StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.ADJUST, a.getReasonCode(), null,
                    List.of(StockLedger.Line.onHand(b, a.getQuantityDelta())));
            decide(ctx, a, AdjustmentRequest.Status.APPROVED, "APPROVED");
            unitTracker.refresh(ctx.tenantId(), b.getHuId(), ctx.who(), ctx.now());
            InventoryTransaction tx = p.transaction();
            recorder.recordStock(ctx.tenantId(), "INVENTORY_TRANSACTION", tx.getId(), tx.getTransactionNumber(), "InventoryTransaction", 0,
                    tx.type().event(), BusinessAudit.Operation.CREATE, "adjust", "POSTED",
                    Map.of("delta", StockViews.q(a.getQuantityDelta()), "adjustment", a.getAdjustmentNumber()), comment,
                    views.posting(p, Map.of("adjustmentNumber", a.getAdjustmentNumber(), "requestedBy", a.getRequestedBy(), "approvedBy", ctx.who())));
            record(ctx, a, "AdjustmentApproved", BusinessAudit.Operation.APPROVE, "adjustments.approved", comment, tx.getTransactionNumber());
            return a.getId();
        });
    }

    public long reject(String tenant, String number, String comment) {
        if (comment == null || comment.isBlank()) {
            throw new ApiException.BusinessRule("COMMENT_REQUIRED", "Say why the adjustment is rejected");
        }
        return runner.decide(tenant, Permission.APPROVE_ADJUSTMENT, number, comment, ctx -> {
            AdjustmentRequest a = pending(ctx, number);
            decide(ctx, a, AdjustmentRequest.Status.REJECTED, "REJECTED");
            record(ctx, a, "AdjustmentRejected", BusinessAudit.Operation.REJECT, "adjustments.rejected", comment, null);
            return a.getId();
        });
    }

    private AdjustmentRequest pending(CommandRunner.Ctx ctx, String number) {
        AdjustmentRequest a = adjustments.findByTenantIdAndAdjustmentNumber(ctx.tenantId(), number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Adjustment", number));
        if (a.getStatus() != AdjustmentRequest.Status.PENDING_APPROVAL) {
            throw new ApiException.Conflict("INVALID_TRANSITION", "Adjustment " + number + " is " + a.getStatus());
        }
        if (ctx.actor().wrote(a.getRequestedBy())) {
            throw new ApiException.Forbidden("FOUR_EYES_REQUIRED", "You asked for adjustment " + number + "; someone else must decide it");
        }
        return a;
    }

    private void decide(CommandRunner.Ctx ctx, AdjustmentRequest a, AdjustmentRequest.Status status, String decision) {
        a.setStatus(status);
        a.touch(ctx.who(), ctx.now());
        adjustments.saveAndFlush(a);
        AdjustmentApproval ap = new AdjustmentApproval(ctx.tenantId(), a.getId(), ctx.who(), decision, ctx.now());
        ap.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        approvals.save(ap);
    }

    private void record(CommandRunner.Ctx ctx, AdjustmentRequest a, String event, BusinessAudit.Operation op, String action, String comment,
                        String transaction) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("adjustmentNumber", a.getAdjustmentNumber());
        data.put("balance", views.balance(balances.findById(a.getBalanceId()).orElseThrow()));
        data.put("quantityDelta", StockViews.q(a.getQuantityDelta()));
        data.put("reasonCode", a.getReasonCode());
        data.put("requestedBy", a.getRequestedBy());
        data.put("status", a.getStatus().name());
        data.put("transactionNumber", transaction);
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("status", a.getStatus().name());
        if (transaction != null) {
            h.put("transaction", transaction);
        }
        recorder.recordStock(ctx.tenantId(), "ADJUSTMENT", a.getId(), a.getAdjustmentNumber(), "Adjustment", a.version(), event, op, action,
                a.getStatus().name(), h, comment, data);
    }
}
