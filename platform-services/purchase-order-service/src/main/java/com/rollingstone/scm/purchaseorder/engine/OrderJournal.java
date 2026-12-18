package com.rollingstone.scm.purchaseorder.engine;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.purchaseorder.change.BusinessAudit;
import com.rollingstone.scm.purchaseorder.change.ChangeRecorder;
import com.rollingstone.scm.purchaseorder.common.error.ApiException;
import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.order.PoHold;
import com.rollingstone.scm.purchaseorder.order.PoStatusHistory;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder;

/**
 * Writes what an order command did, in the command's transaction: the order itself (who changed it last), a
 * po_status_history row for every status change, and the evidence every change leaves - a business_audit row and one
 * outbox event (published to scm.purchase-order.events.v1 and, as an audit envelope, to audit-service).
 */
@Component
public class OrderJournal {

    private final PurchaseOrder.Repository orders;
    private final PoStatusHistory.Repository history;
    private final PoHold.Repository holds;
    private final ChangeRecorder recorder;
    private final OrderViews views;

    public OrderJournal(PurchaseOrder.Repository orders, PoStatusHistory.Repository history, PoHold.Repository holds, ChangeRecorder recorder,
                        OrderViews views) {
        this.orders = orders;
        this.history = history;
        this.holds = holds;
        this.recorder = recorder;
        this.views = views;
    }

    /** The order by number, locked for this transaction (two commands on one order run one after the other). */
    public PurchaseOrder lock(CommandRunner.Ctx ctx, String number) {
        String n = number == null ? "" : number.trim().toUpperCase(java.util.Locale.ROOT);
        PurchaseOrder po = orders.findByTenantIdAndPoNumber(ctx.tenantId(), n).orElseThrow(() -> new ApiException.NotFound("Purchase order", number));
        return orders.lockById(po.getId());
    }

    /** 409 INVALID_TRANSITION unless the order is in one of {@code allowed}. */
    public static void require(PurchaseOrder po, String step, PurchaseOrder.Status... allowed) {
        for (PurchaseOrder.Status s : allowed) {
            if (po.getStatus() == s) {
                return;
            }
        }
        throw new ApiException.Conflict("INVALID_TRANSITION", "Purchase order " + po.getPoNumber() + " is " + po.getStatus() + "; " + step
                + " needs " + java.util.Arrays.stream(allowed).map(Enum::name).reduce((a, b) -> a + " or " + b).orElse("?"));
    }

    /** 422 ORDER_ON_HOLD while a hold is active. */
    public void requireNoHold(PurchaseOrder po, String step) {
        if (holds.countByTenantIdAndPoIdAndReleasedAtIsNull(po.getTenantId(), po.getId()) > 0) {
            throw new ApiException.BusinessRule("ORDER_ON_HOLD", "Purchase order " + po.getPoNumber() + " is on hold; release the hold before you " + step);
        }
    }

    /** The first history row of a new order: created as DRAFT. */
    public void opened(CommandRunner.Ctx ctx, PurchaseOrder po) {
        PoStatusHistory h = new PoStatusHistory(ctx.tenantId(), po.getId(), null, po.getStatus().name(), ctx.now(), cut(ctx.who(), 200), "CREATED");
        h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        history.save(h);
    }

    /** Moves the order to {@code to} and records the change (from, to, who, why). */
    public void status(CommandRunner.Ctx ctx, PurchaseOrder po, PurchaseOrder.Status to, String reason) {
        PurchaseOrder.Status from = po.getStatus();
        po.setStatus(to);
        PoStatusHistory h = new PoStatusHistory(ctx.tenantId(), po.getId(), from == null ? null : from.name(), to.name(), ctx.now(),
                cut(ctx.who(), 200), reason == null ? null : cut(reason, 64));
        h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        history.save(h);
    }

    /** Saves the order as changed by the caller (its row version grows: the next event gets a new version). */
    public PurchaseOrder save(CommandRunner.Ctx ctx, PurchaseOrder po) {
        po.touch(ctx.who(), ctx.now());
        return orders.saveAndFlush(po);
    }

    /**
     * The audit row and outbox event of a command. {@code data} is merged into the event body after the order summary;
     * {@code history} into the audit row's changed fields.
     */
    public void event(CommandRunner.Ctx ctx, PurchaseOrder po, String eventType, BusinessAudit.Operation op, String action, String comment,
                      Map<String, Object> data) {
        Map<String, Object> body = new LinkedHashMap<>(views.eventBody(po));
        if (data != null) {
            body.putAll(data);
        }
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("status", po.getStatus().name());
        h.put("revision", po.getRevisionNumber());
        if (data != null) {
            data.forEach((k, v) -> {
                if (v == null || v instanceof String || v instanceof Number || v instanceof Boolean) {
                    h.put(k, v);
                }
            });
        }
        recorder.recordOrder(ctx.tenantId(), "PURCHASE_ORDER", po.getId(), po.getPoNumber(), "PurchaseOrder", po.version(), eventType, op,
                action, po.getStatus().name(), h, comment, body);
    }

    static String cut(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
