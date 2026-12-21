package com.rollingstone.scm.warehouseoutbound.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouseoutbound.change.BusinessAudit;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundAddress;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundOrder;
import com.rollingstone.scm.warehouseoutbound.picking.PickBatch;
import com.rollingstone.scm.warehouseoutbound.picking.PickConfirmation;
import com.rollingstone.scm.warehouseoutbound.picking.PickContainer;
import com.rollingstone.scm.warehouseoutbound.picking.PickLine;
import com.rollingstone.scm.warehouseoutbound.picking.PickRun;
import com.rollingstone.scm.warehouseoutbound.picking.PickWork;

/**
 * Works out where lines, pick work and the outbound order stand from what is recorded: requested, picked, short,
 * cancelled and shipped quantities, the pick run and its containers. Called after every change that may move a
 * status, inside that change's transaction; writes history rows and, when the order's status moved, an
 * OutboundStatusChanged event. Callers record their own event on the order BEFORE calling it (the outbox needs a new
 * row version per event of one aggregate). When the order becomes STAGED it also announces OutboundStaged: what
 * shipping-service needs to make the shipment (ship-to, the picked lines, every filled container and what is in it).
 *
 * <p>Line: CANCELLED (all cancelled), SHIPPED (something shipped), PICKED (nothing open, something picked), SHORT
 * (nothing open, nothing picked), PICKING (part picked or short), RELEASED (on a pick run), OPEN.</p>
 *
 * <p>Order: CANCELLED (every line cancelled), SHIPPED, SHORTED (every live line done, nothing picked), STAGED (every
 * line done and every container with something in it handed off), PICKED (every line done), RECEIVED (no pick run
 * yet), PICKING (something picked or short), RELEASED.</p>
 */
@Component
public class OutboundState {

    static final int SCALE = 6;

    private final OutboundOrder.Repository orders;
    private final OutboundLine.Repository lines;
    private final PickRun.Repository runs;
    private final PickBatch.Repository batches;
    private final PickWork.Repository works;
    private final PickLine.Repository pickLines;
    private final PickContainer.Repository containers;
    private final PickConfirmation.Repository confirmations;
    private final OutboundAddress.Repository addresses;
    private final OutboundJournal journal;

    public OutboundState(OutboundOrder.Repository orders, OutboundLine.Repository lines, PickRun.Repository runs, PickBatch.Repository batches,
                         PickWork.Repository works, PickLine.Repository pickLines, PickContainer.Repository containers,
                         PickConfirmation.Repository confirmations, OutboundAddress.Repository addresses, OutboundJournal journal) {
        this.addresses = addresses;
        this.orders = orders;
        this.lines = lines;
        this.runs = runs;
        this.batches = batches;
        this.works = works;
        this.pickLines = pickLines;
        this.containers = containers;
        this.confirmations = confirmations;
        this.journal = journal;
    }

    // ------------------------------------------------------------------ quantities

    /** Still to pick (base unit): requested - cancelled - picked - short. */
    public static BigDecimal open(OutboundLine l) {
        return l.getRequestedQty().subtract(l.getCancelledQty()).subtract(l.getPickedQty()).subtract(l.getShortQty());
    }

    /** Still to pick on a pick line: expected - picked - short. */
    public static BigDecimal open(PickLine p) {
        return p.getExpectedQty().subtract(p.getPickedQty()).subtract(p.getShortQty());
    }

    /** Base units -> the order's unit (CS24): 48 EA = 2 CS24, 12 EA = 0.5 CS24. */
    public static BigDecimal toOrderUnits(OutboundLine l, BigDecimal base) {
        BigDecimal f = l.getBaseUnitsPerUom() == null || l.getBaseUnitsPerUom().signum() <= 0 ? BigDecimal.ONE : l.getBaseUnitsPerUom();
        return norm(base.divide(f, SCALE, RoundingMode.HALF_UP));
    }

    /** No trailing zeros, never an exponent: 100.000000 -> 100, not 1E+2. */
    public static BigDecimal norm(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    // ------------------------------------------------------------------ rules (pure, unit-tested)

    static OutboundLine.Status lineStatus(OutboundLine l, boolean released) {
        if (l.getCancelledQty().compareTo(l.getRequestedQty()) >= 0) {
            return OutboundLine.Status.CANCELLED;
        }
        if (l.getShippedQty().signum() > 0) {
            return OutboundLine.Status.SHIPPED;
        }
        if (open(l).signum() <= 0) {
            return l.getPickedQty().signum() > 0 ? OutboundLine.Status.PICKED : OutboundLine.Status.SHORT;
        }
        if (l.getPickedQty().signum() > 0 || l.getShortQty().signum() > 0) {
            return OutboundLine.Status.PICKING;
        }
        return released ? OutboundLine.Status.RELEASED : OutboundLine.Status.OPEN;
    }

    /**
     * @param released     a pick run exists for the order
     * @param filled       containers with something confirmed into them
     * @param handedOff    of those, how many are handed off
     */
    static OutboundOrder.Status orderStatus(List<OutboundLine> ls, boolean released, int filled, int handedOff) {
        List<OutboundLine> live = ls.stream().filter(l -> l.getStatus() != OutboundLine.Status.CANCELLED).toList();
        if (live.isEmpty()) {
            return OutboundOrder.Status.CANCELLED;
        }
        if (live.stream().anyMatch(l -> l.getStatus() == OutboundLine.Status.SHIPPED)) {
            return OutboundOrder.Status.SHIPPED;
        }
        boolean allDone = live.stream().allMatch(l -> open(l).signum() <= 0);
        if (allDone) {
            boolean nothingPicked = live.stream().allMatch(l -> l.getPickedQty().signum() == 0);
            if (nothingPicked) {
                return OutboundOrder.Status.SHORTED;
            }
            return filled > 0 && handedOff >= filled ? OutboundOrder.Status.STAGED : OutboundOrder.Status.PICKED;
        }
        if (!released) {
            return OutboundOrder.Status.RECEIVED;
        }
        if (live.stream().anyMatch(l -> l.getPickedQty().signum() > 0 || l.getShortQty().signum() > 0)) {
            return OutboundOrder.Status.PICKING;
        }
        return OutboundOrder.Status.RELEASED;
    }

    static PickLine.Status pickLineStatus(PickLine p) {
        if (p.getStatus() == PickLine.Status.CANCELLED) {
            return PickLine.Status.CANCELLED;
        }
        if (open(p).signum() <= 0) {
            return p.getPickedQty().signum() > 0 ? PickLine.Status.PICKED : PickLine.Status.SHORT;
        }
        return p.getPickedQty().signum() > 0 || p.getShortQty().signum() > 0 ? PickLine.Status.PARTIALLY_PICKED : PickLine.Status.OPEN;
    }

    static PickWork.Status workStatus(PickWork w, List<PickLine> ls) {
        if (w.getStatus() == PickWork.Status.CANCELLED) {
            return PickWork.Status.CANCELLED;
        }
        List<PickLine> live = ls.stream().filter(p -> p.getStatus() != PickLine.Status.CANCELLED).toList();
        if (!live.isEmpty() && live.stream().allMatch(p -> open(p).signum() <= 0)) {
            return PickWork.Status.COMPLETED;
        }
        if (live.stream().anyMatch(p -> p.getPickedQty().signum() > 0 || p.getShortQty().signum() > 0)) {
            return PickWork.Status.IN_PROGRESS;
        }
        return w.getWorkerSubject() != null ? PickWork.Status.ASSIGNED : PickWork.Status.OPEN;
    }

    // ------------------------------------------------------------------ refresh

    /** Pick line, its work, the work's batch and run: statuses from the quantities (history for work moves). */
    public void refreshWork(CommandRunner.Ctx ctx, PickWork w) {
        List<PickLine> ls = pickLines.findByTenantIdAndWorkIdOrderById(ctx.tenantId(), w.getId());
        for (PickLine p : ls) {
            PickLine.Status s = pickLineStatus(p);
            if (s != p.getStatus()) {
                p.setStatus(s);
                p.touch(ctx.who(), ctx.now());
            }
        }
        PickWork.Status before = w.getStatus();
        PickWork.Status after = workStatus(w, ls);
        if (after != before) {
            w.setStatus(after);
            if (after == PickWork.Status.COMPLETED) {
                w.setCompletedAt(ctx.now());
            }
            w.touch(ctx.who(), ctx.now());
            works.saveAndFlush(w);
            journal.workStatus(ctx, w, before.name(), null);
        }
        PickBatch b = batches.findById(w.getBatchId()).orElseThrow();
        refreshRun(ctx, runs.findById(b.getRunId()).orElseThrow());
    }

    /** A run (and its batches) is COMPLETED when every work is, IN_PROGRESS once any work has started. */
    public void refreshRun(CommandRunner.Ctx ctx, PickRun r) {
        if (r.getStatus() == PickRun.Status.CANCELLED) {
            return;
        }
        List<PickBatch> bs = batches.findByTenantIdAndRunIdOrderById(ctx.tenantId(), r.getId());
        List<PickWork> ws = works.findByTenantIdAndBatchIdInOrderBySequenceNo(ctx.tenantId(), bs.stream().map(PickBatch::getId).toList());
        boolean done = !ws.isEmpty() && ws.stream().allMatch(w -> w.getStatus() == PickWork.Status.COMPLETED || w.getStatus() == PickWork.Status.CANCELLED);
        boolean started = ws.stream().anyMatch(w -> w.getStatus() == PickWork.Status.IN_PROGRESS || w.getStatus() == PickWork.Status.COMPLETED);
        PickRun.Status s = done ? PickRun.Status.COMPLETED : started ? PickRun.Status.IN_PROGRESS : PickRun.Status.OPEN;
        if (s != r.getStatus()) {
            if (r.getStartedAt() == null && s != PickRun.Status.OPEN) {
                r.setStartedAt(ctx.now());
            }
            if (s == PickRun.Status.COMPLETED) {
                r.setCompletedAt(ctx.now());
            }
            r.setStatus(s);
            r.touch(ctx.who(), ctx.now());
            runs.saveAndFlush(r);
        }
        PickBatch.Status bsNew = switch (s) {
            case OPEN -> PickBatch.Status.OPEN;
            case IN_PROGRESS -> PickBatch.Status.IN_PROGRESS;
            case COMPLETED -> PickBatch.Status.COMPLETED;
            case CANCELLED -> PickBatch.Status.CANCELLED;
        };
        for (PickBatch b : bs) {
            if (b.getStatus() != bsNew) {
                b.setStatus(bsNew);
                b.touch(ctx.who(), ctx.now());
            }
        }
    }

    /** Sets every line's status and the order's, recording the order's move (history + OutboundStatusChanged event). */
    public void refresh(CommandRunner.Ctx ctx, OutboundOrder o, String reason, String comment) {
        List<OutboundLine> ls = lines.findByTenantIdAndOrderIdOrderByLineNumber(o.getTenantId(), o.getId());
        List<PickRun> rs = runs.findByTenantIdAndOutboundOrderRefOrderById(o.getTenantId(), o.getId()).stream()
                .filter(r -> r.getStatus() != PickRun.Status.CANCELLED).toList();
        boolean released = !rs.isEmpty();
        for (OutboundLine l : ls) {
            OutboundLine.Status before = l.getStatus();
            OutboundLine.Status s = lineStatus(l, released);
            if (s != before) {
                l.setStatus(s);
                l.touch(ctx.who(), ctx.now());
                lines.saveAndFlush(l);
                journal.lineStatus(ctx, l, before.name());
            }
        }
        int filled = 0;
        int handedOff = 0;
        for (PickRun r : rs) {
            for (PickContainer c : containers.findByTenantIdAndRunIdOrderById(o.getTenantId(), r.getId())) {
                if (!confirmations.findByTenantIdAndContainerIdOrderById(o.getTenantId(), c.getId()).isEmpty()) {
                    filled++;
                    if (c.getStatus() == PickContainer.Status.HANDED_OFF) {
                        handedOff++;
                    }
                }
            }
        }
        OutboundOrder.Status before = o.getStatus();
        OutboundOrder.Status after = orderStatus(ls, released, filled, handedOff);
        if (after != before) {
            o.setStatus(after);
            o.touch(ctx.who(), ctx.now());
            orders.saveAndFlush(o);
            journal.orderStatus(ctx, o, before.name(), reason, comment);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("outboundNumber", o.getOutboundNumber());
            data.put("orderNumber", o.getSourceOrderRef());
            data.put("fulfillmentNumber", o.getFulfillmentRef());
            data.put("from", before.name());
            data.put("to", after.name());
            journal.event(ctx.tenantId(), "OutboundOrder", o.getId(), o.version(), o.getOutboundNumber(), "OutboundStatusChanged",
                    BusinessAudit.Operation.UPDATE, "status", after.name(), comment, data);
            if (after == OutboundOrder.Status.STAGED) {
                // same row version, other event type: the outbox key is (aggregate, version, event type)
                journal.event(ctx.tenantId(), "OutboundOrder", o.getId(), o.version(), o.getOutboundNumber(), "OutboundStaged",
                        BusinessAudit.Operation.UPDATE, "staged", after.name(), comment, staged(o, ls, rs));
            }
        }
    }

    /**
     * The OutboundStaged payload: the order, ship-to, every line with what was picked (base unit) and every container
     * with something in it, with what each holds per line. Picks whose ISSUE inventory refused are left out.
     */
    Map<String, Object> staged(OutboundOrder o, List<OutboundLine> ls, List<PickRun> rs) {
        Map<String, Object> data = InventoryDispatcher.header(o);
        data.put("outboundId", o.getId());
        data.put("ownerCode", o.getOwnerRef());
        data.put("customerCode", o.getDestinationRef());
        data.put("serviceLevel", o.getServiceLevel());
        data.put("shipBy", o.getShipBy() == null ? null : o.getShipBy().toString());
        addresses.findByTenantIdAndOrderIdOrderById(o.getTenantId(), o.getId()).stream()
                .filter(a -> "SHIP_TO".equals(a.getRoleCode())).findFirst().ifPresent(a -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", a.getRecipient());
                    m.put("line1", a.getLine1());
                    m.put("line2", a.getLine2());
                    m.put("city", a.getCity());
                    m.put("subdivision", a.getSubdivision());
                    m.put("postalCode", a.getPostalCode());
                    m.put("countryCode", a.getCountryCode());
                    data.put("shipTo", m);
                });
        List<Map<String, Object>> lv = new ArrayList<>();
        for (OutboundLine l : ls) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("outboundLineId", l.getId());
            m.put("lineNumber", l.getOrderLineNumber());
            m.put("itemCode", l.getItemRef());
            m.put("pickedQuantity", OutboundJournal.plain(l.getPickedQty().subtract(l.getShippedQty())));
            m.put("baseUomCode", l.getBaseUom());
            lv.add(m);
        }
        data.put("lines", lv);
        Map<Long, Long> lineOfPick = new LinkedHashMap<>();
        pickLines.findByTenantIdAndOutboundOrderRefOrderById(o.getTenantId(), o.getId()).forEach(pl -> lineOfPick.put(pl.getId(), pl.getOutboundLineRef()));
        List<Map<String, Object>> cv = new ArrayList<>();
        for (PickRun r : rs) {
            for (PickContainer c : containers.findByTenantIdAndRunIdOrderById(o.getTenantId(), r.getId())) {
                Map<Long, BigDecimal> held = new LinkedHashMap<>();
                for (PickConfirmation pc : confirmations.findByTenantIdAndContainerIdOrderById(o.getTenantId(), c.getId())) {
                    if (pc.getStatus() != PickConfirmation.Status.FAILED && lineOfPick.containsKey(pc.getPickLineId())) {
                        held.merge(lineOfPick.get(pc.getPickLineId()), pc.getQty(), BigDecimal::add);
                    }
                }
                if (held.isEmpty()) {
                    continue;
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("containerId", c.getId());
                m.put("barcode", c.getBarcode());
                m.put("lines", held.entrySet().stream().map(e -> {
                    Map<String, Object> x = new LinkedHashMap<>();
                    x.put("outboundLineId", e.getKey());
                    x.put("quantity", OutboundJournal.plain(e.getValue()));
                    return x;
                }).toList());
                cv.add(m);
            }
        }
        data.put("containers", cv);
        return data;
    }

    /** The order's lines by id (for callers that already locked them). */
    public Map<Long, OutboundLine> linesById(OutboundOrder o) {
        Map<Long, OutboundLine> m = new LinkedHashMap<>();
        lines.findByTenantIdAndOrderIdOrderByLineNumber(o.getTenantId(), o.getId()).forEach(l -> m.put(l.getId(), l));
        return m;
    }

    /** Every pick line of an order across its runs. */
    public List<PickLine> pickLinesOf(OutboundOrder o) {
        return new ArrayList<>(pickLines.findByTenantIdAndOutboundOrderRefOrderById(o.getTenantId(), o.getId()));
    }
}
