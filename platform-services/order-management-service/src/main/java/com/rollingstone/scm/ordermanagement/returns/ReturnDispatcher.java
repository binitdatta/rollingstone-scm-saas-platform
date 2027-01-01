package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.ordermanagement.change.BusinessAudit;
import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.common.security.Permission;
import com.rollingstone.scm.ordermanagement.config.ScmOrderProperties;
import com.rollingstone.scm.ordermanagement.engine.CommandRunner;
import com.rollingstone.scm.ordermanagement.engine.OrderJournal;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices.Delivery;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices.Owner;

/**
 * Tells inventory what happened to returned goods, from the command log: read in a short transaction, sent with no
 * transaction open, the answer stored in another one. The command's id is inventory's Idempotency-Key, so a resend
 * after a lost answer counts once.
 *
 * <ul>
 *   <li>RECEIVE -> POST /receipts into status RETURNED (not sellable).</li>
 *   <li>REGRADE -> POST /status-changes: RESTOCK = AVAILABLE, REPAIR = DAMAGED, RETURN_TO_VENDOR = QUARANTINE.</li>
 *   <li>SCRAP -> POST /returned-stock/scrap: off hand.</li>
 * </ul>
 * No answer, or a 5xx: tried again with doubling back-off. A refusal: FAILED until a person corrects it or resends it.
 */
@Component
public class ReturnDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ReturnDispatcher.class);

    /** Inventory's stock status for goods nobody has graded yet. */
    static final String RETURNED = "RETURNED";

    private record Outgoing(String tenantId, String path, Map<String, Object> body, String key, String onBehalfOf, BigDecimal quantity, Where where) {
    }

    /** Where the goods were put down, to find them again when the warehouse moved them before grading. */
    private record Where(String facility, String owner, String item, String lot, Long balance) {
    }

    private final ScmOrderProperties.Dispatch config;
    private final RemoteServices remote;
    private final CommandRunner runner;
    private final ReturnLedger ledger;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ReturnAuthorization.Repository returns;
    private final ReturnLine.Repository lines;
    private final ReturnReceiptLine.Repository receiptLines;
    private final ReturnSerial.Repository serials;
    private final ReturnDisposition.Repository dispositions;
    private final ReturnCommand.Repository commands;
    private final DisposalRecord.Repository disposals;

    public ReturnDispatcher(ScmOrderProperties properties, RemoteServices remote, CommandRunner runner, ReturnLedger ledger, PlatformTransactionManager txm,
                            Clock clock, ReturnAuthorization.Repository returns, ReturnLine.Repository lines, ReturnReceiptLine.Repository receiptLines,
                            ReturnSerial.Repository serials, ReturnDisposition.Repository dispositions, ReturnCommand.Repository commands,
                            DisposalRecord.Repository disposals) {
        this.config = properties.dispatch();
        this.remote = remote;
        this.runner = runner;
        this.ledger = ledger;
        this.tx = new TransactionTemplate(txm);
        this.clock = clock;
        this.returns = returns;
        this.lines = lines;
        this.receiptLines = receiptLines;
        this.serials = serials;
        this.dispositions = dispositions;
        this.commands = commands;
        this.disposals = disposals;
    }

    @Scheduled(fixedDelayString = "${scm.dispatch.interval:5s}", initialDelayString = "${scm.dispatch.interval:5s}")
    public void sendDue() {
        if (!config.enabled()) {
            return;
        }
        try {
            List<Long> due = tx.execute(s -> commands.due(ReturnCommand.Status.PENDING, clock.instant(), PageRequest.of(0, config.batchSize())));
            due.forEach(this::send);
        } catch (RuntimeException e) {
            log.warn("Return dispatch round failed: {}", e.toString());
        }
    }

    /** Send what a return still has to tell inventory, right after the change that wrote it. */
    public void sendReturn(long returnId) {
        List<Long> ids = tx.execute(s -> commands.idsOf(returnId, ReturnCommand.Status.PENDING));
        ids.forEach(this::send);
    }

    public void send(long commandId) {
        Outgoing out;
        try {
            out = tx.execute(s -> prepare(commandId));
        } catch (RuntimeException e) {
            log.warn("Return command {} cannot be prepared: {}", commandId, e.toString());
            return;
        }
        if (out == null) {
            return;
        }
        if (out.where() != null) {
            try {
                out.body().put("balanceId", find(out));
            } catch (ApiException e) {
                log.debug("Where the returned goods are now could not be looked up; trying where they were put down: {}", e.getMessage());
            }
        }
        Delivery d = remote.deliver(Owner.INVENTORY, out.tenantId(), out.path(), out.body(), out.key(), out.onBehalfOf());
        try {
            runner.system(out.tenantId(), "return-command:" + commandId, ctx -> {
                apply(ctx, commandId, d);
                return null;
            });
        } catch (RuntimeException e) {
            log.warn("Answer to return command {} could not be stored: {}", commandId, e.toString()); // stays PENDING, same key
        }
    }

    private Outgoing prepare(long commandId) {
        ReturnCommand c = commands.findById(commandId).orElse(null);
        if (c == null || c.getStatus() != ReturnCommand.Status.PENDING) {
            return null;
        }
        String t = c.getTenantId();
        ReturnAuthorization a = returns.findByTenantIdAndId(t, c.getAuthorizationId()).orElseThrow();
        ReturnReceiptLine rl = receiptLines.findByTenantIdAndId(t, c.getReceiptLineId()).orElseThrow();
        ReturnLine l = lines.findByTenantIdAndId(t, rl.getLineId()).orElseThrow();
        List<String> sn = (c.getDispositionId() == null ? serials.findByTenantIdAndReceiptLineIdOrderById(t, rl.getId())
                : serials.findByTenantIdAndDispositionIdOrderById(t, c.getDispositionId())).stream().map(ReturnSerial::getSerialNumber).toList();
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("quantity", c.getQuantity());
        if (!sn.isEmpty()) {
            b.put("serialNumbers", sn);
        }
        String path;
        Where where = new Where(a.getFacilityRef(), a.getOwnerRef(), l.getItemRef(), rl.getLotRef(), rl.getBalanceRef());
        switch (c.getOperation()) {
            case RECEIVE -> {
                where = null;
                b.put("facilityCode", a.getFacilityRef());
                b.put("ownerCode", a.getOwnerRef());
                b.put("itemCode", l.getItemRef());
                b.put("locationCode", rl.getLocationRef());
                b.put("uom", l.getUom());
                if (rl.getLotRef() != null) {
                    b.put("lotCode", rl.getLotRef());
                }
                b.put("statusCode", RETURNED);
                b.put("reference", a.getRmaNumber());
                b.put("reasonCode", "CUSTOMER_RETURN");
                path = "/api/v1/receipts";
            }
            case REGRADE -> {
                ReturnDisposition d = dispositions.findByTenantIdAndId(t, c.getDispositionId()).orElseThrow();
                b.put("balanceId", rl.getBalanceRef());
                b.put("toStatusCode", statusFor(d.getDispositionType()));
                b.put("reasonCode", "RETURN_" + d.getDispositionType().name());
                path = "/api/v1/status-changes";
            }
            case SCRAP -> {
                b.put("balanceId", rl.getBalanceRef());
                b.put("reference", a.getRmaNumber());
                path = "/api/v1/returned-stock/scrap";
            }
            default -> throw new IllegalStateException(c.getOperation().name());
        }
        return new Outgoing(t, path, b, OrderJournal.uuid(c.getCommandUuid()).toString(), c.getOnBehalfOf(), c.getQuantity(), where);
    }

    static String statusFor(ReturnDisposition.Type type) {
        return switch (type) {
            case RESTOCK -> "AVAILABLE";
            case REPAIR -> "DAMAGED";
            case RETURN_TO_VENDOR -> "QUARANTINE";
            case SCRAP -> throw new IllegalArgumentException("scrap leaves the stock");
        };
    }

    /** The balance the goods stand on: where they were put down, or, when they were moved since, where enough of them are. */
    private Long find(Outgoing out) {
        Where w = out.where();
        Long elsewhere = null;
        for (JsonNode s : remote.stock(out.tenantId(), w.facility(), w.owner(), w.item(), w.lot(), RETURNED)) {
            boolean enough = s.path("available").decimalValue(BigDecimal.ZERO).compareTo(out.quantity()) >= 0;
            if (enough && s.path("id").asLong() == w.balance()) {
                return w.balance();
            }
            if (enough && elsewhere == null) {
                elsewhere = s.path("id").asLong();
            }
        }
        return elsewhere == null ? w.balance() : elsewhere;
    }

    private void apply(CommandRunner.Ctx ctx, long commandId, Delivery d) {
        Long returnId = commands.authorizationIdOf(commandId);
        ReturnAuthorization a = ledger.lock(returnId, returns.orderIdOf(returnId));
        ReturnCommand c = commands.lockById(commandId);
        // a late success still counts: inventory did it
        if (c.getStatus() != ReturnCommand.Status.PENDING && !(c.getStatus() == ReturnCommand.Status.FAILED && d.confirmed())) {
            return;
        }
        ReturnReceiptLine rl = receiptLines.findByTenantIdAndId(ctx.tenantId(), c.getReceiptLineId()).orElseThrow();
        ReturnDisposition disposition = c.getDispositionId() == null ? null : dispositions.findByTenantIdAndId(ctx.tenantId(), c.getDispositionId()).orElseThrow();
        c.setAttempts(c.getAttempts() + 1);
        if (!d.confirmed() && d.outcome() == Delivery.Outcome.RETRY && c.getAttempts() < config.maxAttempts()) {
            c.setLastError(cut(d.error()));
            c.setNextAttemptAt(ctx.now().plus(backoff(c.getAttempts())));
            c.touch(ctx.who(), ctx.now());
            commands.save(c);
            return; // still PENDING: no event for every try
        }
        c.setNextAttemptAt(null);
        if (d.confirmed()) {
            c.setStatus(ReturnCommand.Status.CONFIRMED);
            c.setConfirmedAt(ctx.now());
            c.setLastError(null);
            c.setResultRef(d.body() == null ? null : d.body().path("transactionNumber").asString(null));
            if (c.getOperation() == ReturnCommand.Operation.RECEIVE) {
                rl.setBalanceRef(balance(d.body()));
                rl.setStatus(ReturnReceiptLine.Status.IN_STOCK);
            } else {
                disposition.setStatus(ReturnDisposition.Status.DONE);
                if (c.getOperation() == ReturnCommand.Operation.SCRAP) {
                    DisposalRecord x = new DisposalRecord(ctx.tenantId(), disposition.getId(), c.getCommandUuid(), disposition.getDisposalMethod(),
                            disposition.getEvidenceRef(), c.getQuantity(), ctx.now());
                    ledger.open(ctx, x);
                    disposals.save(x);
                }
            }
        } else {
            c.setStatus(ReturnCommand.Status.FAILED);
            c.setLastError(cut(d.error()));
            if (disposition == null) {
                rl.setStatus(ReturnReceiptLine.Status.FAILED);
            } else {
                disposition.setStatus(ReturnDisposition.Status.FAILED);
            }
        }
        if (disposition == null) {
            rl.touch(ctx.who(), ctx.now());
            receiptLines.saveAndFlush(rl);
        } else {
            disposition.touch(ctx.who(), ctx.now());
            dispositions.saveAndFlush(disposition);
        }
        c.touch(ctx.who(), ctx.now());
        commands.saveAndFlush(c);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("commandId", OrderJournal.uuid(c.getCommandUuid()).toString());
        data.put("operation", c.getOperation().name());
        data.put("quantity", OrderJournal.plain(c.getQuantity()));
        data.put("inventoryTransaction", c.getResultRef());
        data.put("error", c.getLastError());
        ledger.record(ctx, a, a.getStatus(), d.confirmed() ? "ReturnStock" + word(c.getOperation()) : "ReturnStockFailed", BusinessAudit.Operation.UPDATE,
                "return.stock-" + c.getStatus().name().toLowerCase(java.util.Locale.ROOT), null, null, data);
        ledger.progress(ctx, a);
    }

    private static String word(ReturnCommand.Operation op) {
        return switch (op) {
            case RECEIVE -> "Booked";
            case REGRADE -> "Regraded";
            case SCRAP -> "Scrapped";
        };
    }

    private static Long balance(JsonNode answer) {
        JsonNode id = answer == null ? null : answer.path("lines").path(0).path("balanceId");
        if (id == null || !id.isNumber()) {
            throw new IllegalStateException("inventory's answer names no balance");
        }
        return id.asLong();
    }

    /** After the cause is gone (inventory setup put right, say): send the FAILED commands of a return again. */
    public int resend(String tenant, String rma) {
        long[] id = new long[1];
        int n = runner.decide(tenant, Permission.RETURN_RESEND, rma, rma, ctx -> {
            ReturnAuthorization a = ledger.lock(ctx, rma);
            id[0] = a.getId();
            List<Long> failed = commands.idsOf(a.getId(), ReturnCommand.Status.FAILED);
            if (failed.isEmpty()) {
                throw new ApiException.Conflict("NOTHING_TO_RESEND", "Return " + rma + " has nothing inventory refused");
            }
            for (Long cid : failed) {
                ReturnCommand c = commands.lockById(cid);
                c.setStatus(ReturnCommand.Status.PENDING);
                c.setAttempts(0);
                c.setNextAttemptAt(ctx.now().plus(config.firstRetry()));
                c.touch(ctx.who(), ctx.now());
                commands.saveAndFlush(c);
                if (c.getDispositionId() == null) {
                    ReturnReceiptLine rl = receiptLines.findByTenantIdAndId(ctx.tenantId(), c.getReceiptLineId()).orElseThrow();
                    rl.setStatus(ReturnReceiptLine.Status.SENDING);
                    rl.touch(ctx.who(), ctx.now());
                    receiptLines.saveAndFlush(rl);
                } else {
                    ReturnDisposition d = dispositions.findByTenantIdAndId(ctx.tenantId(), c.getDispositionId()).orElseThrow();
                    d.setStatus(ReturnDisposition.Status.SENDING);
                    d.touch(ctx.who(), ctx.now());
                    dispositions.saveAndFlush(d);
                }
            }
            ledger.record(ctx, a, a.getStatus(), "ReturnStockResent", BusinessAudit.Operation.UPDATE, "return.stock-resend", null, null, Map.of("commands", failed.size()));
            return failed.size();
        });
        sendReturn(id[0]);
        return n;
    }

    private Duration backoff(int attempts) {
        Duration d = config.firstRetry().multipliedBy(1L << Math.min(attempts - 1, 20));
        return d.compareTo(config.maxBackoff()) > 0 ? config.maxBackoff() : d;
    }

    private static String cut(String s) {
        return s == null ? null : s.length() > 1000 ? s.substring(0, 1000) : s;
    }
}
