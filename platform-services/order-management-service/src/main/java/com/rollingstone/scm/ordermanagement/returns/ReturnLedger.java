package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.ordermanagement.change.BusinessAudit;
import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.engine.CommandRunner;
import com.rollingstone.scm.ordermanagement.engine.OrderJournal;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.returns.ReturnAuthorization.Status;

/**
 * What every change of a return shares: the locks (order first, then the return: the same for everybody, so nobody
 * waits in a circle), the status worked out from what arrived and was decided, its history, audit row and event.
 */
@Component
public class ReturnLedger {

    private final OrderHeader.Repository orders;
    private final ReturnAuthorization.Repository returns;
    private final ReturnLine.Repository lines;
    private final ReturnReceipt.Repository receipts;
    private final ReturnReceiptLine.Repository receiptLines;
    private final ReturnCommand.Repository commands;
    private final RefundRequest.Repository refunds;
    private final ReturnStatusHistory.Repository history;
    private final OrderJournal journal;

    public ReturnLedger(OrderHeader.Repository orders, ReturnAuthorization.Repository returns, ReturnLine.Repository lines,
                        ReturnReceipt.Repository receipts, ReturnReceiptLine.Repository receiptLines, ReturnCommand.Repository commands,
                        RefundRequest.Repository refunds, ReturnStatusHistory.Repository history, OrderJournal journal) {
        this.orders = orders;
        this.returns = returns;
        this.lines = lines;
        this.receipts = receipts;
        this.receiptLines = receiptLines;
        this.commands = commands;
        this.refunds = refunds;
        this.history = history;
        this.journal = journal;
    }

    /** The return, locked for this transaction (and its order, whose returns share one returnable quantity). */
    public ReturnAuthorization lock(CommandRunner.Ctx ctx, String rmaNumber) {
        List<Object[]> k = returns.keys(ctx.tenantId(), rmaNumber);
        if (k.isEmpty()) {
            throw new ApiException.NotFound("Return", rmaNumber);
        }
        return lock((Long) k.getFirst()[0], (Long) k.getFirst()[1]);
    }

    ReturnAuthorization lock(Long id, Long orderId) {
        orders.lockById(orderId);
        return returns.lockById(id);
    }

    void open(CommandRunner.Ctx ctx, GovernedEntity e) {
        e.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
    }

    /** Saves the return with a new version and writes its audit row and event; {@code from}: its status before. */
    void record(CommandRunner.Ctx ctx, ReturnAuthorization a, Status from, String event, BusinessAudit.Operation op, String action, String reason,
                String comment, Map<String, Object> more) {
        a.touch(ctx.who(), ctx.now());
        returns.saveAndFlush(a);
        if (from != a.getStatus()) {
            ReturnStatusHistory h = new ReturnStatusHistory(ctx.tenantId(), a.getId(), OrderJournal.bytes(UUID.randomUUID()), from == null ? null : from.name(),
                    a.getStatus().name(), ctx.now(), reason, comment);
            open(ctx, h);
            history.save(h);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("rmaNumber", a.getRmaNumber());
        data.put("orderNumber", a.getOrderNumber());
        data.put("customerAccountNumber", a.getCustomerRef());
        data.put("facilityCode", a.getFacilityRef());
        data.put("returnStatus", a.getStatus().name());
        data.putAll(more);
        journal.event(ctx.tenantId(), "Return", a.getId(), a.version(), a.getRmaNumber(), event, op, action, a.getStatus().name(), comment, data);
    }

    /**
     * The status of an authorized return from its figures: nothing arrived AUTHORIZED, part RECEIVING, all RECEIVED,
     * and CLOSED once everything that arrived is graded, booked in inventory, and no refund waits for a decision.
     */
    void progress(CommandRunner.Ctx ctx, ReturnAuthorization a) {
        Status before = a.getStatus();
        if (before != Status.AUTHORIZED && before != Status.RECEIVING && before != Status.RECEIVED) {
            return;
        }
        String t = ctx.tenantId();
        List<ReturnLine> ls = lines.findByTenantIdAndAuthorizationIdOrderByLineNumber(t, a.getId());
        BigDecimal authorized = ls.stream().map(ReturnLine::getAuthorizedQty).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal received = ls.stream().map(ReturnLine::getReceivedQty).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal graded = ls.stream().map(ReturnLine::getGradedQty).reduce(BigDecimal.ZERO, BigDecimal::add);
        Status now = received.signum() == 0 ? Status.AUTHORIZED : received.compareTo(authorized) < 0 ? Status.RECEIVING : Status.RECEIVED;
        if (now == Status.RECEIVED && graded.compareTo(received) == 0
                && commands.idsOf(a.getId(), ReturnCommand.Status.PENDING).isEmpty() && commands.idsOf(a.getId(), ReturnCommand.Status.FAILED).isEmpty()
                && refunds.findByTenantIdAndAuthorizationIdOrderById(t, a.getId()).stream().noneMatch(r -> r.getStatus() == RefundRequest.Status.PROPOSED)) {
            now = Status.CLOSED;
            a.setClosedAt(ctx.now());
        }
        if (now != before) {
            a.setStatus(now);
            record(ctx, a, before, now == Status.CLOSED ? "ReturnClosed" : "ReturnStatusChanged", BusinessAudit.Operation.UPDATE,
                    "return." + now.name().toLowerCase(java.util.Locale.ROOT), null, null, Map.of("previousStatus", before.name()));
        }
    }

    /** True when every line of the receipt that counts has all its goods graded, and at least one line counts. */
    boolean fullyGraded(ReturnReceipt r) {
        List<ReturnReceiptLine> ls = receiptLines.findByTenantIdAndReceiptIdOrderById(r.getTenantId(), r.getId()).stream()
                .filter(l -> l.getStatus() != ReturnReceiptLine.Status.WITHDRAWN).toList();
        return !ls.isEmpty() && ls.stream().allMatch(l -> l.getGradedQty().compareTo(l.getReceivedQty()) == 0);
    }

    ReturnReceipt receipt(ReturnReceiptLine l) {
        return receipts.findByTenantIdAndId(l.getTenantId(), l.getReceiptId()).orElseThrow();
    }
}
