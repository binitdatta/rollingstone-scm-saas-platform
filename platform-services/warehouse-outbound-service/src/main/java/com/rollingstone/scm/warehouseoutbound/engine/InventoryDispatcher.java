package com.rollingstone.scm.warehouseoutbound.engine;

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

import com.rollingstone.scm.warehouseoutbound.change.BusinessAudit;
import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.common.security.Permission;
import com.rollingstone.scm.warehouseoutbound.config.ScmOutboundProperties;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.outbound.AllocationProjection;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundCancellation;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundOrder;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundShortage;
import com.rollingstone.scm.warehouseoutbound.picking.PickConfirmation;
import com.rollingstone.scm.warehouseoutbound.picking.PickException;
import com.rollingstone.scm.warehouseoutbound.picking.PickInventoryCommand;
import com.rollingstone.scm.warehouseoutbound.picking.PickLine;
import com.rollingstone.scm.warehouseoutbound.picking.ShortPick;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices.AllocationInfo;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices.Delivery;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices.Owner;

/**
 * Sends the command log to inventory-service. Each command is read in a short transaction, sent over HTTP with NO
 * transaction open, and its outcome applied in another short transaction (outbound order row locked first, then the
 * command: the same order as every warehouse command, so they cannot deadlock). The command id is inventory's
 * Idempotency-Key, so a resend after a lost answer is counted once.
 *
 * <ul>
 *   <li>ISSUE -> POST /api/v1/allocations/{key}/issue {quantity, balanceId, serialNumbers?}: the confirmation becomes ISSUED and
 *       order-management hears OutboundPicked.</li>
 *   <li>RELEASE -> POST /api/v1/allocations/{key}/release {quantity, balanceId?, reasonCode}: the short pick or the
 *       cancellation becomes RELEASED and order-management hears OutboundShorted (it backorders the quantity).
 *       "Nothing reserved" (422 NOTHING_RESERVED) is an answer, not a failure: there was nothing to give back.</li>
 * </ul>
 * Every answer from inventory carries the allocation's totals; they are mirrored into allocation_projection and sent on
 * to order-management with the event, so its reservation shows what inventory holds. Calls go as
 * scm-warehouse-outbound-service with {@code X-On-Behalf-Of} = the picker or supervisor. A 5xx / timeout is retried with
 * doubling back-off; a refusal (4xx) or too many attempts makes the command FAILED (and opens a pick exception) until a
 * supervisor resends it.
 */
@Component
public class InventoryDispatcher {

    private static final Logger log = LoggerFactory.getLogger(InventoryDispatcher.class);

    /** A command ready to send. */
    record Outgoing(String tenantId, String path, Map<String, Object> body, String key, String onBehalfOf) {
    }

    private final ScmOutboundProperties.Dispatch config;
    private final RemoteServices remote;
    private final CommandRunner runner;
    private final OutboundJournal journal;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final PickInventoryCommand.Repository commands;
    private final OutboundOrder.Repository orders;
    private final OutboundLine.Repository lines;
    private final PickConfirmation.Repository confirmations;
    private final ShortPick.Repository shorts;
    private final PickLine.Repository pickLines;
    private final PickException.Repository exceptions;
    private final OutboundShortage.Repository shortages;
    private final OutboundCancellation.Repository cancellations;
    private final AllocationProjection.Repository projections;
    private final PickSerials serials;

    public InventoryDispatcher(ScmOutboundProperties properties, RemoteServices remote, CommandRunner runner, OutboundJournal journal,
                               PlatformTransactionManager txm, Clock clock, PickInventoryCommand.Repository commands, OutboundOrder.Repository orders,
                               OutboundLine.Repository lines, PickConfirmation.Repository confirmations, ShortPick.Repository shorts,
                               PickLine.Repository pickLines, PickException.Repository exceptions, OutboundShortage.Repository shortages,
                               OutboundCancellation.Repository cancellations, AllocationProjection.Repository projections,
                               PickSerials serials) {
        this.config = properties.dispatch();
        this.remote = remote;
        this.runner = runner;
        this.journal = journal;
        this.tx = new TransactionTemplate(txm);
        this.clock = clock;
        this.commands = commands;
        this.orders = orders;
        this.lines = lines;
        this.confirmations = confirmations;
        this.shorts = shorts;
        this.pickLines = pickLines;
        this.exceptions = exceptions;
        this.shortages = shortages;
        this.cancellations = cancellations;
        this.projections = projections;
        this.serials = serials;
    }

    // ------------------------------------------------------------------ scheduling

    @Scheduled(fixedDelayString = "${scm.dispatch.interval:5s}", initialDelayString = "${scm.dispatch.interval:5s}")
    public void sendDue() {
        if (!config.enabled()) {
            return;
        }
        try {
            List<Long> due = tx.execute(s -> commands.due(PickInventoryCommand.Status.PENDING, clock.instant(), PageRequest.of(0, config.batchSize()))
                    .stream().map(PickInventoryCommand::getId).toList());
            due.forEach(this::send);
        } catch (RuntimeException e) {
            log.warn("Dispatch round failed: {}", e.toString());
        }
    }

    /** Send every PENDING command of an outbound order now (right after the change that wrote them, or a resend). */
    public void sendOrder(long orderId) {
        List<Long> ids = tx.execute(s -> orders.findById(orderId).map(o ->
                commands.findByTenantIdAndOutboundOrderRefAndStatus(o.getTenantId(), orderId, PickInventoryCommand.Status.PENDING).stream()
                        .map(PickInventoryCommand::getId).toList()).orElse(List.of()));
        ids.forEach(this::send);
    }

    // ------------------------------------------------------------------ one command

    public void send(long commandId) {
        Outgoing out;
        try {
            out = tx.execute(s -> prepare(commandId));
        } catch (RuntimeException e) {
            log.warn("Inventory command {} cannot be prepared: {}", commandId, e.toString());
            return;
        }
        if (out == null) {
            return;
        }
        Delivery d = remote.deliver(Owner.INVENTORY, out.tenantId(), out.path(), out.body(), out.key(), out.onBehalfOf());
        try {
            runner.system(out.tenantId(), "inventory-command:" + commandId, ctx -> {
                apply(ctx, commandId, d);
                return null;
            });
        } catch (RuntimeException e) {
            // the answer is lost for now; the command stays PENDING and is sent again (same key: counted once)
            log.warn("Answer to inventory command {} could not be stored: {}", commandId, e.toString());
        }
    }

    private Outgoing prepare(long commandId) {
        PickInventoryCommand c = commands.findById(commandId).orElse(null);
        if (c == null || c.getStatus() != PickInventoryCommand.Status.PENDING) {
            return null;
        }
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("quantity", c.getQuantity());
        if (c.getBalanceRef() != null) {
            b.put("balanceId", c.getBalanceRef());
        }
        String path = switch (c.getCommandType()) {
            case ISSUE -> {
                List<String> units = serials.of(c.getTenantId(), c.getConfirmationId());
                if (!units.isEmpty()) {
                    b.put("serialNumbers", units);
                }
                yield "/api/v1/allocations/" + c.getAllocationKey() + "/issue";
            }
            case RELEASE -> {
                b.put("reasonCode", c.getShortPickId() != null ? "SHORT_PICK" : "OUTBOUND_CANCELLED");
                yield "/api/v1/allocations/" + c.getAllocationKey() + "/release";
            }
        };
        return new Outgoing(c.getTenantId(), path, b, OutboundJournal.uuid(c.getCommandUuid()).toString(), c.getOnBehalfOf());
    }

    private void apply(CommandRunner.Ctx ctx, long commandId, Delivery d) {
        PickInventoryCommand peek = commands.findById(commandId).orElseThrow();
        OutboundOrder o = orders.lockById(peek.getOutboundOrderRef());
        PickInventoryCommand c = commands.lockById(commandId);
        // a late success still counts: inventory did it (e.g. after a supervisor resent a FAILED command)
        if (c.getStatus() != PickInventoryCommand.Status.PENDING && !(c.getStatus() == PickInventoryCommand.Status.FAILED && d.confirmed())) {
            return;
        }
        OutboundLine line = lines.lockById(c.getOutboundLineRef());
        c.setAttempts(c.getAttempts() + 1);
        boolean nothingReserved = c.getCommandType() == PickInventoryCommand.Type.RELEASE && "NOTHING_RESERVED".equals(d.errorCode());
        if (d.confirmed() || nothingReserved) {
            c.setStatus(PickInventoryCommand.Status.CONFIRMED);
            c.setCompletedAt(ctx.now());
            c.setNextAttemptAt(null);
            c.setLastError(nothingReserved ? truncate(d.error()) : null);
            AllocationInfo info = d.confirmed() ? RemoteServices.allocationInfo(d.body()) : null;
            if (info != null) {
                c.setTargetReference(info.allocationKey());
                mirror(ctx, line, info);
            }
            c.touch(ctx.who(), ctx.now());
            commands.saveAndFlush(c);
            confirmed(ctx, o, line, c, info, nothingReserved);
            return;
        }
        if (d.outcome() == Delivery.Outcome.RETRY && c.getAttempts() < config.maxAttempts()) {
            c.setLastError(truncate(d.error()));
            c.setNextAttemptAt(ctx.now().plus(backoff(c.getAttempts())));
            c.touch(ctx.who(), ctx.now());
            commands.save(c);
            return; // still PENDING: no event for every retry
        }
        c.setStatus(PickInventoryCommand.Status.FAILED);
        c.setLastError(truncate(d.error()));
        c.setNextAttemptAt(null);
        c.touch(ctx.who(), ctx.now());
        commands.saveAndFlush(c);
        failed(ctx, o, line, c);
    }

    /** Inventory did it: the record the command was written for moves on, and order-management is told. */
    private void confirmed(CommandRunner.Ctx ctx, OutboundOrder o, OutboundLine line, PickInventoryCommand c, AllocationInfo info, boolean nothingReserved) {
        String eventType;
        String kind = null;
        String reason = null;
        Long pickLineId = null;
        List<String> units = List.of();
        if (c.getConfirmationId() != null) {
            units = serials.issued(ctx, c.getConfirmationId());
            PickConfirmation pc = confirmations.findByTenantIdAndId(ctx.tenantId(), c.getConfirmationId()).orElseThrow();
            pc.setStatus(PickConfirmation.Status.ISSUED);
            pc.touch(ctx.who(), ctx.now());
            confirmations.saveAndFlush(pc);
            pickLineId = pc.getPickLineId();
            eventType = "OutboundPicked";
        } else if (c.getShortPickId() != null) {
            ShortPick sp = shorts.findByTenantIdAndId(ctx.tenantId(), c.getShortPickId()).orElseThrow();
            sp.setStatus(ShortPick.Status.RELEASED);
            sp.setResolution(nothingReserved ? "NOTHING_RESERVED" : "RELEASED");
            sp.touch(ctx.who(), ctx.now());
            shorts.saveAndFlush(sp);
            shortages.findByTenantIdAndShortPickRef(ctx.tenantId(), sp.getId()).ifPresent(s -> {
                s.setStatus(OutboundShortage.Status.REPORTED);
                s.setResolutionCode("BACKORDER_IN_ORDER_MANAGEMENT");
                s.touch(ctx.who(), ctx.now());
                shortages.saveAndFlush(s);
            });
            pickLineId = sp.getPickLineId();
            kind = "SHORT_PICK";
            reason = sp.getReasonCode();
            eventType = "OutboundShorted";
        } else {
            OutboundCancellation x = cancellations.findByTenantIdAndId(ctx.tenantId(), c.getCancellationRef()).orElseThrow();
            x.setStatus(OutboundCancellation.Status.RELEASED);
            x.touch(ctx.who(), ctx.now());
            cancellations.saveAndFlush(x);
            kind = "CANCELLED";
            reason = x.getReasonCode();
            eventType = "OutboundShorted";
        }
        if (pickLineId != null) {
            for (PickException e : exceptions.findByTenantIdAndPickLineIdAndStatus(ctx.tenantId(), pickLineId, PickException.Status.OPEN)) {
                e.setStatus(PickException.Status.RESOLVED);
                e.setResolvedAt(ctx.now());
                e.touch(ctx.who(), ctx.now());
            }
        }
        o.touch(ctx.who(), ctx.now());
        orders.saveAndFlush(o);
        Map<String, Object> data = header(o);
        if (kind != null) {
            data.put("kind", kind);
            data.put("reasonCode", reason);
        }
        data.put("commandId", OutboundJournal.uuid(c.getCommandUuid()).toString());
        Map<String, Object> entry = lineEntry(line, c.getQuantity(), info);
        if (!units.isEmpty()) {
            entry.put("serialNumbers", units); // order-management keeps them with the order line
        }
        data.put("lines", List.of(entry));
        journal.event(ctx.tenantId(), "OutboundOrder", o.getId(), o.version(), o.getOutboundNumber(), eventType, BusinessAudit.Operation.UPDATE,
                eventType.equals("OutboundPicked") ? "picked" : "shorted", o.getStatus().name(), null, data);
    }

    /** Inventory refused (or never answered): the record is FAILED and a supervisor gets a pick exception. */
    private void failed(CommandRunner.Ctx ctx, OutboundOrder o, OutboundLine line, PickInventoryCommand c) {
        Long pickLineId = null;
        if (c.getConfirmationId() != null) {
            PickConfirmation pc = confirmations.findByTenantIdAndId(ctx.tenantId(), c.getConfirmationId()).orElseThrow();
            pc.setStatus(PickConfirmation.Status.FAILED);
            pc.touch(ctx.who(), ctx.now());
            pickLineId = pc.getPickLineId();
        } else if (c.getShortPickId() != null) {
            ShortPick sp = shorts.findByTenantIdAndId(ctx.tenantId(), c.getShortPickId()).orElseThrow();
            sp.setStatus(ShortPick.Status.FAILED);
            sp.touch(ctx.who(), ctx.now());
            pickLineId = sp.getPickLineId();
        } else {
            OutboundCancellation x = cancellations.findByTenantIdAndId(ctx.tenantId(), c.getCancellationRef()).orElseThrow();
            x.setStatus(OutboundCancellation.Status.FAILED);
            x.touch(ctx.who(), ctx.now());
        }
        if (pickLineId != null) {
            PickLine p = pickLines.findByTenantIdAndId(ctx.tenantId(), pickLineId).orElseThrow();
            PickException e = new PickException(ctx.tenantId(), p.getWorkId(), p.getId(),
                    c.getCommandType() == PickInventoryCommand.Type.ISSUE ? "ISSUE_REFUSED" : "RELEASE_REFUSED");
            e.setDetail(truncate("Inventory did not take the " + c.getCommandType().name().toLowerCase() + " of "
                    + OutboundJournal.plain(c.getQuantity()) + " " + p.getUom() + " " + p.getItemRef() + " at " + p.getLocationRef() + ": "
                    + (c.getLastError() == null ? "no answer" : c.getLastError())));
            e.setStatus(PickException.Status.OPEN);
            e.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            exceptions.save(e);
        }
        Map<String, Object> data = header(o);
        data.put("commandId", OutboundJournal.uuid(c.getCommandUuid()).toString());
        data.put("commandType", c.getCommandType().name());
        data.put("allocationKey", c.getAllocationKey());
        data.put("lineNumber", line.getOrderLineNumber());
        data.put("quantity", OutboundJournal.plain(c.getQuantity()));
        data.put("attempts", c.getAttempts());
        data.put("error", c.getLastError());
        journal.event(ctx.tenantId(), "PickInventoryCommand", c.getId(), c.version(), data.get("commandId").toString(), "InventoryCommandFailed",
                BusinessAudit.Operation.UPDATE, "inventory-command.failed", c.getStatus().name(), null, data);
    }

    /** allocation_projection takes inventory's own totals: a resend or a late answer cannot count twice. */
    void mirror(CommandRunner.Ctx ctx, OutboundLine line, AllocationInfo info) {
        AllocationProjection p = projections.findByTenantIdAndLineIdAndAllocationRef(ctx.tenantId(), line.getId(), info.id()).orElse(null);
        if (p == null) {
            p = new AllocationProjection(ctx.tenantId(), line.getId(), info.id(), info.allocationKey() == null ? line.getAllocationKey() : info.allocationKey());
            p.setSourceVersion(0L);
            p.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        }
        p.setAllocatedQty(info.reserved());
        p.setConsumedQty(info.issued());
        p.setReleasedQty(info.released());
        p.setStatus(info.status() == null ? "UNKNOWN" : info.status());
        p.setSourceVersion(p.getSourceVersion() + 1);
        p.touch(ctx.who(), ctx.now());
        projections.saveAndFlush(p);
    }

    /** What every event order-management reads starts with. */
    static Map<String, Object> header(OutboundOrder o) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("outboundNumber", o.getOutboundNumber());
        data.put("orderNumber", o.getSourceOrderRef());
        data.put("fulfillmentNumber", o.getFulfillmentRef());
        data.put("facilityCode", o.getFacilityRef());
        return data;
    }

    /** One line of an event: the order line, the quantity in base and order units, and inventory's totals when known. */
    static Map<String, Object> lineEntry(OutboundLine l, BigDecimal base, AllocationInfo info) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lineNumber", l.getOrderLineNumber());
        m.put("itemCode", l.getItemRef());
        m.put("allocationKey", l.getAllocationKey());
        m.put("baseQuantity", OutboundJournal.plain(base));
        m.put("baseUomCode", l.getBaseUom());
        m.put("quantity", OutboundJournal.plain(OutboundState.toOrderUnits(l, base)));
        m.put("uomCode", l.getUomCode());
        if (info != null) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("reserved", OutboundJournal.plain(info.reserved()));
            a.put("issued", OutboundJournal.plain(info.issued()));
            a.put("released", OutboundJournal.plain(info.released()));
            m.put("allocation", a);
        }
        return m;
    }

    // ------------------------------------------------------------------ resend

    /** A supervisor sends the FAILED commands of an outbound order again (after fixing the cause). Attempts start from zero. */
    public int resend(String tenant, String outboundNumber) {
        long[] orderId = new long[1];
        int n = runner.decide(tenant, Permission.SUPERVISE, outboundNumber, outboundNumber, ctx -> {
            OutboundOrder o0 = orders.findByTenantIdAndOutboundNumber(ctx.tenantId(), outboundNumber)
                    .orElseThrow(() -> new ApiException.NotFound("Outbound order", outboundNumber));
            OutboundOrder o = orders.lockById(o0.getId());
            orderId[0] = o.getId();
            List<PickInventoryCommand> failed = commands.findByTenantIdAndOutboundOrderRefAndStatus(ctx.tenantId(), o.getId(),
                    PickInventoryCommand.Status.FAILED);
            if (failed.isEmpty()) {
                throw new ApiException.Conflict("NOTHING_TO_RESEND", "Outbound order " + outboundNumber + " has no FAILED inventory commands");
            }
            for (PickInventoryCommand c : failed) {
                String previous = c.getLastError();
                c.setStatus(PickInventoryCommand.Status.PENDING);
                c.setAttempts(0);
                c.setNextAttemptAt(ctx.now().plus(config.firstRetry()));
                c.touch(ctx.who(), ctx.now());
                commands.saveAndFlush(c);
                if (c.getConfirmationId() != null) {
                    confirmations.findByTenantIdAndId(ctx.tenantId(), c.getConfirmationId()).ifPresent(pc -> {
                        pc.setStatus(PickConfirmation.Status.PENDING_ISSUE);
                        pc.touch(ctx.who(), ctx.now());
                    });
                } else if (c.getShortPickId() != null) {
                    shorts.findByTenantIdAndId(ctx.tenantId(), c.getShortPickId()).ifPresent(sp -> {
                        sp.setStatus(ShortPick.Status.PENDING_RELEASE);
                        sp.touch(ctx.who(), ctx.now());
                    });
                } else if (c.getCancellationRef() != null) {
                    cancellations.findByTenantIdAndId(ctx.tenantId(), c.getCancellationRef()).ifPresent(x -> {
                        x.setStatus(OutboundCancellation.Status.PENDING_RELEASE);
                        x.touch(ctx.who(), ctx.now());
                    });
                }
                journal.event(ctx.tenantId(), "PickInventoryCommand", c.getId(), c.version(), OutboundJournal.uuid(c.getCommandUuid()).toString(),
                        "InventoryCommandResent", BusinessAudit.Operation.UPDATE, "inventory-command.resend", "PENDING", null,
                        Map.of("commandType", c.getCommandType().name(), "outboundNumber", outboundNumber,
                                "previousError", previous == null ? "" : previous));
            }
            return failed.size();
        });
        sendOrder(orderId[0]);
        return n;
    }

    // ------------------------------------------------------------------ helpers

    private Duration backoff(int attempts) {
        Duration d = config.firstRetry().multipliedBy(1L << Math.min(attempts - 1, 20));
        return d.compareTo(config.maxBackoff()) > 0 ? config.maxBackoff() : d;
    }

    private static String truncate(String s) {
        return s == null ? null : s.length() > 1000 ? s.substring(0, 1000) : s;
    }
}
