package com.rollingstone.scm.inbound.engine;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.inbound.change.BusinessAudit;
import com.rollingstone.scm.inbound.common.error.ApiException;
import com.rollingstone.scm.inbound.common.security.Permission;
import com.rollingstone.scm.inbound.config.ScmInboundProperties;
import com.rollingstone.scm.inbound.receiving.InboundOrder;
import com.rollingstone.scm.inbound.receiving.InboundOrderLine;
import com.rollingstone.scm.inbound.receiving.PutawayConfirmation;
import com.rollingstone.scm.inbound.receiving.PutawayPlan;
import com.rollingstone.scm.inbound.receiving.PutawayWork;
import com.rollingstone.scm.inbound.receiving.Receipt;
import com.rollingstone.scm.inbound.receiving.ReceiptCommand;
import com.rollingstone.scm.inbound.receiving.ReceiptHuContent;
import com.rollingstone.scm.inbound.receiving.ReceiptHu;
import com.rollingstone.scm.inbound.receiving.ReceiptLine;
import com.rollingstone.scm.inbound.remote.RemoteServices;
import com.rollingstone.scm.inbound.remote.RemoteServices.Delivery;
import com.rollingstone.scm.inbound.remote.RemoteServices.Owner;

/**
 * Sends the command log. Each command is read in a short transaction, sent over HTTP with NO transaction open, and
 * its outcome applied in another short transaction under a row lock (a command another thread already settled is
 * left alone). The command id is the target's Idempotency-Key, so a resend after a lost answer is counted once.
 *
 * <ul>
 *   <li>INVENTORY_RECEIPT -> inventory-service POST /api/v1/receipts (accepted quantity at the receiving location);
 *       on success the line's putaway task gets the inventory balance to move from and becomes OPEN.</li>
 *   <li>PO_RECEIPT -> purchase-order-service POST /api/v1/purchase-orders/{n}/receipts (everything that arrived,
 *       the rejected part as damaged).</li>
 *   <li>Putaway confirmations -> inventory-service POST /api/v1/movements (confirm=true).</li>
 * </ul>
 * Calls go as scm-inbound-service with {@code X-On-Behalf-Of} = the person who confirmed, so the targets' audit
 * shows both. A 5xx / timeout is retried with doubling back-off; a refusal (4xx) or too many attempts makes the
 * command FAILED until a supervisor resends it.
 */
@Component
public class ReceiptDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ReceiptDispatcher.class);

    private final ScmInboundProperties.Dispatch config;
    private final RemoteServices remote;
    private final CommandRunner runner;
    private final InboundJournal journal;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ReceiptCommand.Repository commands;
    private final PutawayConfirmation.Repository confirmations;
    private final PutawayWork.Repository works;
    private final PutawayPlan.Repository plans;
    private final ReceiptLine.Repository lines;
    private final Receipt.Repository receipts;
    private final InboundOrder.Repository orders;
    private final InboundOrderLine.Repository orderLines;
    private final ReceiptHu.Repository hus;
    private final ReceiptHuContent.Repository huContents;

    public ReceiptDispatcher(ScmInboundProperties properties, RemoteServices remote, CommandRunner runner, InboundJournal journal,
                             PlatformTransactionManager txm, Clock clock, ReceiptCommand.Repository commands,
                             PutawayConfirmation.Repository confirmations, PutawayWork.Repository works, PutawayPlan.Repository plans,
                             ReceiptLine.Repository lines, Receipt.Repository receipts, InboundOrder.Repository orders,
                             InboundOrderLine.Repository orderLines, ReceiptHu.Repository hus, ReceiptHuContent.Repository huContents) {
        this.config = properties.dispatch();
        this.remote = remote;
        this.runner = runner;
        this.journal = journal;
        this.tx = new TransactionTemplate(txm);
        this.clock = clock;
        this.commands = commands;
        this.confirmations = confirmations;
        this.works = works;
        this.plans = plans;
        this.lines = lines;
        this.receipts = receipts;
        this.orders = orders;
        this.orderLines = orderLines;
        this.hus = hus;
        this.huContents = huContents;
    }

    /** A command ready to send. */
    record Outgoing(String tenantId, Owner owner, String path, Map<String, Object> body, String key, String onBehalfOf) {
    }

    // ------------------------------------------------------------------ scheduling

    @Scheduled(fixedDelayString = "${scm.dispatch.interval:5s}", initialDelayString = "${scm.dispatch.interval:5s}")
    public void sendDue() {
        if (!config.enabled()) {
            return;
        }
        try {
            List<Long> due = tx.execute(s -> commands.due(ReceiptCommand.Status.PENDING, clock.instant(), PageRequest.of(0, config.batchSize()))
                    .stream().map(ReceiptCommand::getId).toList());
            due.forEach(this::sendCommand);
            List<Long> moves = tx.execute(s -> confirmations.due(PutawayConfirmation.Status.PENDING, clock.instant(), PageRequest.of(0, config.batchSize()))
                    .stream().map(PutawayConfirmation::getId).toList());
            moves.forEach(this::sendPutaway);
        } catch (RuntimeException e) {
            log.warn("Dispatch round failed: {}", e.toString());
        }
    }

    /** Send every PENDING command of a receipt now (right after it was confirmed or resent). */
    public void sendReceipt(long receiptId) {
        List<Long> ids = tx.execute(s -> {
            Receipt r = receipts.findById(receiptId).orElseThrow();
            List<Long> lineIds = lines.findByTenantIdAndReceiptIdOrderByLineNumber(r.getTenantId(), receiptId).stream().map(ReceiptLine::getId).toList();
            return lineIds.isEmpty() ? List.<Long>of() : commands.findByTenantIdAndReceiptLineIdInAndStatus(r.getTenantId(), lineIds, ReceiptCommand.Status.PENDING)
                    .stream().map(ReceiptCommand::getId).toList();
        });
        ids.forEach(this::sendCommand);
    }

    // ------------------------------------------------------------------ receipt commands

    public void sendCommand(long commandId) {
        Outgoing out;
        try {
            out = tx.execute(s -> prepare(commandId));
        } catch (RuntimeException e) {
            log.warn("Receipt command {} cannot be prepared: {}", commandId, e.toString());
            return;
        }
        if (out == null) {
            return;
        }
        Delivery d = remote.deliver(out.owner(), out.tenantId(), out.path(), out.body(), out.key(), out.onBehalfOf());
        runner.system(out.tenantId(), "receipt-command:" + commandId, ctx -> {
            applyCommand(ctx, commandId, d);
            return null;
        });
    }

    private Outgoing prepare(long commandId) {
        ReceiptCommand c = commands.findById(commandId).orElse(null);
        if (c == null || c.getStatus() != ReceiptCommand.Status.PENDING) {
            return null;
        }
        String t = c.getTenantId();
        ReceiptLine l = lines.findByTenantIdAndId(t, c.getReceiptLineId()).orElseThrow();
        Receipt r = receipts.findByTenantIdAndId(t, l.getReceiptId()).orElseThrow();
        InboundOrder o = orders.findByTenantIdAndId(t, l.getOrderId()).orElseThrow();
        InboundOrderLine ol = orderLines.findByTenantIdAndId(t, l.getOrderLineId()).orElseThrow();
        String key = InboundJournal.uuid(c.getCommandId()).toString();
        String ref = r.getReceiptNumber() + "-" + l.getLineNumber();
        Map<String, Object> b = new LinkedHashMap<>();
        if (c.getCommandType() == ReceiptCommand.Type.INVENTORY_RECEIPT) {
            b.put("facilityCode", o.getFacilityRef());
            b.put("ownerCode", ol.getOwnerRef());
            b.put("itemCode", ol.getItemRef());
            b.put("locationCode", l.getReceivingLocationRef());
            b.put("quantity", c.getQuantity());
            // no "uom": the quantity is already in the item base unit, which inventory then uses
            b.put("lotCode", l.getLotCode());
            b.put("expiresOn", l.getExpiresOn());
            huContents.findByTenantIdAndReceiptLineId(t, l.getId()).stream().findFirst()
                    .flatMap(hc -> hus.findByTenantIdAndId(t, hc.getHuId())).ifPresent(h -> b.put("lpn", h.getLpn()));
            b.put("reference", ref);
            return new Outgoing(t, Owner.INVENTORY, "/api/v1/receipts", b, key, c.getCreatedBy());
        }
        if (ol.getPoNumber() == null) {
            throw new IllegalStateException("inbound order line " + ol.getId() + " has no purchase order");
        }
        b.put("receiptId", UUID.nameUUIDFromBytes(("inbound:" + t + ":" + r.getReceiptNumber()).getBytes(StandardCharsets.UTF_8)));
        b.put("receiptLineRef", ref);
        b.put("lineNumber", ol.getPoLineRef());
        b.put("scheduleNumber", ol.getPoScheduleRef());
        b.put("movementType", "RECEIPT");
        b.put("quantity", c.getQuantity());
        b.put("uomCode", ol.getUomCode());
        b.put("occurredAt", c.getSubmittedAt());
        b.put("damagedQty", l.getRejectedQty().signum() > 0 ? l.getRejectedQty() : null);
        return new Outgoing(t, Owner.PURCHASE_ORDER, "/api/v1/purchase-orders/" + ol.getPoNumber() + "/receipts", b, key, c.getCreatedBy());
    }

    private void applyCommand(CommandRunner.Ctx ctx, long commandId, Delivery d) {
        ReceiptCommand c = commands.lockById(commandId);
        // a late success still counts: the target did it (e.g. after a supervisor resend of a FAILED command)
        if (c.getStatus() != ReceiptCommand.Status.PENDING && !(c.getStatus() == ReceiptCommand.Status.FAILED && d.confirmed())) {
            return;
        }
        c.setAttempts(c.getAttempts() + 1);
        String event;
        if (d.confirmed()) {
            c.setStatus(ReceiptCommand.Status.CONFIRMED);
            c.setConfirmedAt(ctx.now());
            c.setLastError(null);
            c.setNextAttemptAt(null);
            JsonNode a = d.body();
            if (c.getCommandType() == ReceiptCommand.Type.INVENTORY_RECEIPT) {
                c.setTargetReference(a.path("transactionNumber").asString(null));
                c.setInventoryTransactionRef(a.path("id").isNumber() ? a.path("id").asLong() : null);
                JsonNode first = a.path("lines").path(0);
                Long balance = first.path("balanceId").isNumber() ? first.path("balanceId").asLong() : null;
                String stockUom = first.path("uom").asString(null);
                works.findByTenantIdAndReceiptLineId(ctx.tenantId(), c.getReceiptLineId()).ifPresent(w -> {
                    if (w.getStatus() == PutawayWork.Status.WAITING_STOCK) {
                        w.setBalanceRef(balance);
                        w.setUomCode(stockUom);
                        w.setStatus(PutawayWork.Status.OPEN);
                        w.touch(ctx.who(), ctx.now());
                        works.save(w);
                    }
                });
            } else {
                c.setTargetReference(a.path("poNumber").asString(null));
            }
            event = "ReceiptCommandConfirmed";
        } else if (d.outcome() == Delivery.Outcome.RETRY && c.getAttempts() < config.maxAttempts()) {
            c.setLastError(truncate(d.error()));
            c.setNextAttemptAt(ctx.now().plus(backoff(c.getAttempts())));
            c.touch(ctx.who(), ctx.now());
            commands.save(c);
            return; // still PENDING: no event for every retry
        } else {
            c.setStatus(ReceiptCommand.Status.FAILED);
            c.setLastError(truncate(d.error()));
            c.setNextAttemptAt(null);
            event = "ReceiptCommandFailed";
        }
        c.touch(ctx.who(), ctx.now());
        commands.saveAndFlush(c);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("commandId", InboundJournal.uuid(c.getCommandId()).toString());
        data.put("commandType", c.getCommandType().name());
        data.put("quantity", ReceivingService.plain(c.getQuantity()));
        data.put("targetReference", c.getTargetReference());
        data.put("attempts", c.getAttempts());
        data.put("error", c.getLastError());
        journal.event(ctx.tenantId(), "ReceiptCommand", c.getId(), c.version(), data.get("commandId").toString(), event,
                BusinessAudit.Operation.UPDATE, "receipt-command." + c.getStatus().name().toLowerCase(), c.getStatus().name(), null, data);
    }

    /**
     * A supervisor sends the FAILED commands of a receipt again (after fixing the cause: a location blocked, an order on
     * hold ...). Attempts start again from zero.
     */
    public int resendReceipt(String tenant, String receiptNumber) {
        long[] receiptId = new long[1];
        int n = runner.decide(tenant, Permission.SUPERVISE, receiptNumber, receiptNumber, ctx -> {
            Receipt r = receipts.findByTenantIdAndReceiptNumber(ctx.tenantId(), receiptNumber).orElseThrow(() -> new ApiException.NotFound("Receipt", receiptNumber));
            receiptId[0] = r.getId();
            List<Long> lineIds = lines.findByTenantIdAndReceiptIdOrderByLineNumber(ctx.tenantId(), r.getId()).stream().map(ReceiptLine::getId).toList();
            List<ReceiptCommand> failed = lineIds.isEmpty() ? List.of()
                    : commands.findByTenantIdAndReceiptLineIdInAndStatus(ctx.tenantId(), lineIds, ReceiptCommand.Status.FAILED);
            if (failed.isEmpty()) {
                throw new ApiException.Conflict("NOTHING_TO_RESEND", "Receipt " + receiptNumber + " has no FAILED commands");
            }
            for (ReceiptCommand c : failed) {
                c.setStatus(ReceiptCommand.Status.PENDING);
                c.setAttempts(0);
                c.setNextAttemptAt(firstPickup(ctx.now()));
                c.touch(ctx.who(), ctx.now());
                commands.saveAndFlush(c);
                journal.event(ctx.tenantId(), "ReceiptCommand", c.getId(), c.version(), InboundJournal.uuid(c.getCommandId()).toString(),
                        "ReceiptCommandResent", BusinessAudit.Operation.UPDATE, "receipt-command.resend", "PENDING", null,
                        Map.of("commandType", c.getCommandType().name(), "previousError", c.getLastError() == null ? "" : c.getLastError()));
            }
            return failed.size();
        });
        sendReceipt(receiptId[0]);
        return n;
    }

    // ------------------------------------------------------------------ putaway moves

    public void sendPutaway(long confirmationId) {
        Outgoing out;
        try {
            out = tx.execute(s -> {
                PutawayConfirmation pc = confirmations.findById(confirmationId).orElse(null);
                if (pc == null || pc.getStatus() != PutawayConfirmation.Status.PENDING) {
                    return null;
                }
                PutawayWork w = works.findByTenantIdAndId(pc.getTenantId(), pc.getWorkId()).orElseThrow();
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("balanceId", w.getBalanceRef());
                b.put("toLocationCode", pc.getDestinationLocationRef());
                b.put("quantity", pc.getConfirmedQty());
                b.put("taskRef", w.getWorkNumber());
                b.put("confirm", true);
                return new Outgoing(pc.getTenantId(), Owner.INVENTORY, "/api/v1/movements", b, InboundJournal.uuid(pc.getCommandId()).toString(),
                        pc.getCreatedBy());
            });
        } catch (RuntimeException e) {
            log.warn("Putaway confirmation {} cannot be prepared: {}", confirmationId, e.toString());
            return;
        }
        if (out == null) {
            return;
        }
        Delivery d = remote.deliver(out.owner(), out.tenantId(), out.path(), out.body(), out.key(), out.onBehalfOf());
        runner.system(out.tenantId(), "putaway:" + confirmationId, ctx -> {
            applyPutaway(ctx, confirmationId, d);
            return null;
        });
    }

    private void applyPutaway(CommandRunner.Ctx ctx, long confirmationId, Delivery d) {
        PutawayConfirmation pc = confirmations.lockById(confirmationId);
        if (pc.getStatus() != PutawayConfirmation.Status.PENDING && !(pc.getStatus() == PutawayConfirmation.Status.FAILED && d.confirmed())) {
            return;
        }
        PutawayWork w = works.lockById(pc.getWorkId());
        pc.setAttempts(pc.getAttempts() + 1);
        String event;
        if (d.confirmed()) {
            pc.setStatus(PutawayConfirmation.Status.CONFIRMED);
            pc.setConfirmedAt(ctx.now());
            pc.setLastError(null);
            pc.setNextAttemptAt(null);
            pc.setInventoryTransactionRef(d.body().path("id").isNumber() ? d.body().path("id").asLong() : null);
            w.setConfirmedQty(w.getConfirmedQty().add(pc.getConfirmedQty()));
            w.setDestinationLocationRef(pc.getDestinationLocationRef());
            event = "PutawayConfirmed";
        } else if (d.outcome() == Delivery.Outcome.RETRY && pc.getAttempts() < config.maxAttempts()) {
            pc.setLastError(truncate(d.error()));
            pc.setNextAttemptAt(ctx.now().plus(backoff(pc.getAttempts())));
            pc.touch(ctx.who(), ctx.now());
            confirmations.save(pc);
            return;
        } else {
            pc.setStatus(PutawayConfirmation.Status.FAILED);
            pc.setLastError(truncate(d.error()));
            pc.setNextAttemptAt(null);
            event = "PutawayMoveFailed";
        }
        pc.touch(ctx.who(), ctx.now());
        confirmations.saveAndFlush(pc);
        boolean pending = confirmations.findByTenantIdAndWorkIdOrderById(ctx.tenantId(), w.getId()).stream()
                .anyMatch(x -> x.getStatus() == PutawayConfirmation.Status.PENDING);
        w.setStatus(w.getConfirmedQty().compareTo(w.getPlannedQty()) >= 0 ? PutawayWork.Status.COMPLETED
                : pending || w.getConfirmedQty().signum() > 0 ? PutawayWork.Status.IN_PROGRESS : PutawayWork.Status.OPEN);
        w.touch(ctx.who(), ctx.now());
        works.saveAndFlush(w);
        if (w.getStatus() == PutawayWork.Status.COMPLETED) {
            PutawayPlan p = plans.findByTenantIdAndId(ctx.tenantId(), w.getPlanId()).orElseThrow();
            boolean done = works.findByTenantIdAndPlanId(ctx.tenantId(), p.getId()).stream()
                    .allMatch(x -> x.getStatus() == PutawayWork.Status.COMPLETED || x.getStatus() == PutawayWork.Status.CANCELLED);
            if (done && p.getStatus() == PutawayPlan.Status.OPEN) {
                p.setStatus(PutawayPlan.Status.COMPLETED);
                p.touch(ctx.who(), ctx.now());
                plans.save(p);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("workNumber", w.getWorkNumber());
        data.put("quantity", ReceivingService.plain(pc.getConfirmedQty()));
        data.put("fromLocationCode", w.getSourceLocationRef());
        data.put("toLocationCode", pc.getDestinationLocationRef());
        data.put("taskStatus", w.getStatus().name());
        data.put("error", pc.getLastError());
        journal.event(ctx.tenantId(), "PutawayWork", w.getId(), w.version(), w.getWorkNumber(), event, BusinessAudit.Operation.UPDATE,
                "putaway." + (d.confirmed() ? "confirm" : "fail"), w.getStatus().name(), null, data);
    }

    /** A supervisor resends the FAILED moves of a putaway task. */
    public int resendPutaway(String tenant, String workNumber) {
        List<Long> ids = runner.decide(tenant, Permission.SUPERVISE, workNumber, workNumber, ctx -> {
            PutawayWork w = works.findByTenantIdAndWorkNumber(ctx.tenantId(), workNumber).orElseThrow(() -> new ApiException.NotFound("Putaway task", workNumber));
            List<PutawayConfirmation> failed = confirmations.findByTenantIdAndWorkIdOrderById(ctx.tenantId(), w.getId()).stream()
                    .filter(x -> x.getStatus() == PutawayConfirmation.Status.FAILED).toList();
            if (failed.isEmpty()) {
                throw new ApiException.Conflict("NOTHING_TO_RESEND", "Putaway task " + workNumber + " has no FAILED moves");
            }
            BigDecimal open = w.getPlannedQty().subtract(w.getConfirmedQty());
            for (PutawayConfirmation pc : failed) {
                pc.setStatus(PutawayConfirmation.Status.PENDING);
                pc.setAttempts(0);
                pc.setNextAttemptAt(firstPickup(ctx.now()));
                pc.touch(ctx.who(), ctx.now());
                confirmations.save(pc);
            }
            if (open.signum() > 0) {
                w.setStatus(PutawayWork.Status.IN_PROGRESS);
                w.touch(ctx.who(), ctx.now());
                works.saveAndFlush(w);
                journal.event(ctx.tenantId(), "PutawayWork", w.getId(), w.version(), workNumber, "PutawayMoveResent", BusinessAudit.Operation.UPDATE,
                        "putaway.resend", w.getStatus().name(), null, Map.of("moves", failed.size()));
            }
            return failed.stream().map(PutawayConfirmation::getId).toList();
        });
        ids.forEach(this::sendPutaway);
        return ids.size();
    }

    /**
     * When the background job may first pick up a new command: one retry interval later. The request that created it
     * sends it at once; the job only takes over when that send did not settle it (no double send of the same key).
     */
    public java.time.Instant firstPickup(java.time.Instant now) {
        return now.plus(config.firstRetry());
    }

    private Duration backoff(int attempts) {
        Duration d = config.firstRetry().multipliedBy(1L << Math.min(attempts - 1, 20));
        return d.compareTo(config.maxBackoff()) > 0 ? config.maxBackoff() : d;
    }

    private static String truncate(String s) {
        return s == null ? null : s.length() > 1000 ? s.substring(0, 1000) : s;
    }
}
