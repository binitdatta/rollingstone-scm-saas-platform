package com.rollingstone.scm.inbound.engine;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.inbound.change.BusinessAudit;
import com.rollingstone.scm.inbound.common.error.ApiException;
import com.rollingstone.scm.inbound.common.security.Permission;
import com.rollingstone.scm.inbound.engine.InboundRequests.PutawayBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.ResolveBody;
import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.receiving.InboundOrder;
import com.rollingstone.scm.inbound.receiving.PutawayConfirmation;
import com.rollingstone.scm.inbound.receiving.PutawayWork;
import com.rollingstone.scm.inbound.receiving.Receipt;
import com.rollingstone.scm.inbound.receiving.ReceiptDiscrepancy;
import com.rollingstone.scm.inbound.remote.RemoteServices;
import com.rollingstone.scm.inbound.tenant.TenantContext;

/**
 * Putaway: the scan at the destination of a task (any part of what is still open), sent to inventory as a confirmed
 * movement through the command log. And the supervisor's decisions on receiving discrepancies.
 */
@Service
public class PutawayService {

    private final CommandRunner runner;
    private final TenantContext tenants;
    private final RemoteServices remote;
    private final InboundJournal journal;
    private final ReceiptDispatcher dispatcher;
    private final PutawayWork.Repository works;
    private final PutawayConfirmation.Repository confirmations;
    private final Receipt.Repository receipts;
    private final InboundOrder.Repository orders;
    private final ReceiptDiscrepancy.Repository discrepancies;

    public PutawayService(CommandRunner runner, TenantContext tenants, RemoteServices remote, InboundJournal journal, ReceiptDispatcher dispatcher,
                          PutawayWork.Repository works, PutawayConfirmation.Repository confirmations, Receipt.Repository receipts,
                          InboundOrder.Repository orders, ReceiptDiscrepancy.Repository discrepancies) {
        this.runner = runner;
        this.tenants = tenants;
        this.remote = remote;
        this.journal = journal;
        this.dispatcher = dispatcher;
        this.works = works;
        this.confirmations = confirmations;
        this.receipts = receipts;
        this.orders = orders;
        this.discrepancies = discrepancies;
    }

    /**
     * Move (part of) a task's stock to {@code toLocationCode}: refused while inventory has not confirmed the receipt
     * (WAITING_STOCK), for more than is still open, or to the location it already is in. Idempotency-Key.
     */
    public CommandRunner.Result confirm(String tenant, String workNumber, PutawayBody b, String key, String source) {
        String tenantId = tenants.operate(tenant, Permission.PUTAWAY).tenantId();
        PutawayWork peek = works.findByTenantIdAndWorkNumber(tenantId, workNumber).orElseThrow(() -> new ApiException.NotFound("Putaway task", workNumber));
        Receipt r = receipts.findByTenantIdAndId(tenantId, peek.getReceiptId()).orElseThrow();
        InboundOrder o = orders.findByTenantIdAndId(tenantId, r.getOrderId()).orElseThrow();
        remote.location(tenantId, o.getFacilityRef(), b.toLocationCode(), true, "toLocationCode");
        CommandRunner.Result result = runner.run(tenant, Permission.PUTAWAY, "putaway.confirm:" + workNumber, key, source, workNumber, b, ctx -> {
            PutawayWork w = works.lockById(peek.getId());
            if (w.getStatus() == PutawayWork.Status.WAITING_STOCK) {
                throw new ApiException.Conflict("PUTAWAY_WAITING_FOR_STOCK", "Inventory has not confirmed the receipt of task " + workNumber
                        + " yet; the stock cannot be moved before it is on hand");
            }
            if (w.getStatus() != PutawayWork.Status.OPEN && w.getStatus() != PutawayWork.Status.IN_PROGRESS) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Putaway task " + workNumber + " is " + w.getStatus());
            }
            if (b.toLocationCode().equals(w.getSourceLocationRef())) {
                throw new ApiException.BusinessRule("SAME_LOCATION", "toLocationCode: the stock is already in " + w.getSourceLocationRef());
            }
            BigDecimal pending = confirmations.findByTenantIdAndWorkIdOrderById(ctx.tenantId(), w.getId()).stream()
                    .filter(x -> x.getStatus() == PutawayConfirmation.Status.PENDING).map(PutawayConfirmation::getConfirmedQty)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal open = w.getPlannedQty().subtract(w.getConfirmedQty()).subtract(pending);
            BigDecimal qty = b.quantity() == null ? open : b.quantity();
            if (open.signum() <= 0 || qty.compareTo(open) > 0) {
                throw new ApiException.BusinessRule("PUTAWAY_MORE_THAN_OPEN", "Task " + workNumber + " has " + ReceivingService.plain(open.max(BigDecimal.ZERO))
                        + " still to put away");
            }
            PutawayConfirmation pc = new PutawayConfirmation(ctx.tenantId(), w.getId(), InboundJournal.bytes(UUID.randomUUID()), qty, b.toLocationCode());
            pc.setStatus(PutawayConfirmation.Status.PENDING);
            pc.setAttempts(0);
            pc.setNextAttemptAt(dispatcher.firstPickup(ctx.now()));
            pc.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            confirmations.save(pc);
            w.setStatus(PutawayWork.Status.IN_PROGRESS);
            w.touch(ctx.who(), ctx.now());
            works.saveAndFlush(w);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("workNumber", workNumber);
            d.put("quantity", ReceivingService.plain(qty));
            d.put("fromLocationCode", w.getSourceLocationRef());
            d.put("toLocationCode", b.toLocationCode());
            journal.event(ctx.tenantId(), "PutawayWork", w.getId(), w.version(), workNumber, "PutawayMoveRequested", BusinessAudit.Operation.UPDATE,
                    "putaway.request", w.getStatus().name(), null, d);
            return pc.getId();
        });
        dispatcher.sendPutaway(result.id());
        return result;
    }

    static final Set<String> RESOLUTIONS = Set.of("INVESTIGATING", "RESOLVED", "WAIVED");

    /** INVESTIGATING, RESOLVED or WAIVED (the last two need a note and close the discrepancy). */
    public long resolve(String tenant, long id, ResolveBody b) {
        return runner.decide(tenant, Permission.SUPERVISE, "discrepancy " + id, b, ctx -> {
            if (!RESOLUTIONS.contains(b.resolution())) {
                throw new ApiException.BusinessRule("INVALID_RESOLUTION", "resolution must be one of " + RESOLUTIONS);
            }
            ReceiptDiscrepancy d = discrepancies.findByTenantIdAndId(ctx.tenantId(), id).orElseThrow(() -> new ApiException.NotFound("Discrepancy", id));
            if (d.getStatus() == ReceiptDiscrepancy.Status.RESOLVED || d.getStatus() == ReceiptDiscrepancy.Status.WAIVED) {
                throw new ApiException.Conflict("DISCREPANCY_CLOSED", "Discrepancy " + id + " is already " + d.getStatus());
            }
            ReceiptDiscrepancy.Status to = ReceiptDiscrepancy.Status.valueOf(b.resolution());
            if (to != ReceiptDiscrepancy.Status.INVESTIGATING && (b.note() == null || b.note().isBlank())) {
                throw new ApiException.BusinessRule("NOTE_REQUIRED", "Say how it was settled (note)");
            }
            d.setStatus(to);
            d.setResolutionCode(b.resolutionCode());
            d.touch(ctx.who(), ctx.now());
            discrepancies.saveAndFlush(d);
            journal.event(ctx.tenantId(), "ReceiptDiscrepancy", d.getId(), d.version(), String.valueOf(d.getId()), "ReceiptDiscrepancy" + camel(to.name()),
                    BusinessAudit.Operation.UPDATE, "discrepancy." + to.name().toLowerCase(), to.name(), b.note(),
                    Map.of("type", d.getDiscrepancyType().name(), "expectedQty", ReceivingService.plain(d.getExpectedQty()),
                            "actualQty", ReceivingService.plain(d.getActualQty())));
            return d.getId();
        });
    }

    private static String camel(String s) {
        return s.charAt(0) + s.substring(1).toLowerCase();
    }
}
