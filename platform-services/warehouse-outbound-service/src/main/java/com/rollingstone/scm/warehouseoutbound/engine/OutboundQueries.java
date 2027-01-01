package com.rollingstone.scm.warehouseoutbound.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.common.web.PageResponse;
import com.rollingstone.scm.warehouseoutbound.common.web.Paging;
import com.rollingstone.scm.warehouseoutbound.model.PickStrategy;
import com.rollingstone.scm.warehouseoutbound.outbound.AllocationProjection;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundAddress;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundCancellation;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundHold;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLineStatusHistory;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundOrder;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundShortage;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundStatusHistory;
import com.rollingstone.scm.warehouseoutbound.outbound.ShipmentLineProjection;
import com.rollingstone.scm.warehouseoutbound.outbound.ShipmentProjection;
import com.rollingstone.scm.warehouseoutbound.picking.PickBatch;
import com.rollingstone.scm.warehouseoutbound.picking.PickConfirmation;
import com.rollingstone.scm.warehouseoutbound.picking.PickContainer;
import com.rollingstone.scm.warehouseoutbound.picking.PickException;
import com.rollingstone.scm.warehouseoutbound.picking.PickHandoff;
import com.rollingstone.scm.warehouseoutbound.picking.PickInventoryCommand;
import com.rollingstone.scm.warehouseoutbound.picking.PickLine;
import com.rollingstone.scm.warehouseoutbound.picking.PickRun;
import com.rollingstone.scm.warehouseoutbound.picking.PickStatusHistory;
import com.rollingstone.scm.warehouseoutbound.picking.PickWork;
import com.rollingstone.scm.warehouseoutbound.picking.ShortPick;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantContext;

/** Every read of the warehouse API and UI: outbound orders, pick work, failed inventory commands and the dashboard counts. */
@Service
@Transactional(readOnly = true)
public class OutboundQueries {

    private static final Sort NEWEST = Sort.by(Sort.Direction.DESC, "id");

    private final TenantContext tenants;
    private final OutboundOrder.Repository orders;
    private final OutboundLine.Repository lines;
    private final OutboundAddress.Repository addresses;
    private final OutboundHold.Repository holds;
    private final OutboundStatusHistory.Repository history;
    private final OutboundLineStatusHistory.Repository lineHistory;
    private final OutboundCancellation.Repository cancellations;
    private final OutboundShortage.Repository shortages;
    private final AllocationProjection.Repository projections;
    private final ShipmentProjection.Repository shipments;
    private final ShipmentLineProjection.Repository shipmentLines;
    private final PickStrategy.Repository strategies;
    private final PickRun.Repository runs;
    private final PickBatch.Repository batches;
    private final PickWork.Repository works;
    private final PickLine.Repository pickLines;
    private final PickContainer.Repository containers;
    private final PickConfirmation.Repository confirmations;
    private final PickSerials serials;
    private final ShortPick.Repository shorts;
    private final PickHandoff.Repository handoffs;
    private final PickException.Repository exceptions;
    private final PickStatusHistory.Repository workHistory;
    private final PickInventoryCommand.Repository commands;

    public OutboundQueries(TenantContext tenants, OutboundOrder.Repository orders, OutboundLine.Repository lines, OutboundAddress.Repository addresses,
                           OutboundHold.Repository holds, OutboundStatusHistory.Repository history, OutboundLineStatusHistory.Repository lineHistory,
                           OutboundCancellation.Repository cancellations, OutboundShortage.Repository shortages,
                           AllocationProjection.Repository projections, ShipmentProjection.Repository shipments,
                           ShipmentLineProjection.Repository shipmentLines, PickStrategy.Repository strategies, PickRun.Repository runs,
                           PickBatch.Repository batches, PickWork.Repository works, PickLine.Repository pickLines, PickContainer.Repository containers,
                           PickConfirmation.Repository confirmations, PickSerials serials, ShortPick.Repository shorts, PickHandoff.Repository handoffs,
                           PickException.Repository exceptions, PickStatusHistory.Repository workHistory, PickInventoryCommand.Repository commands) {
        this.tenants = tenants;
        this.orders = orders;
        this.lines = lines;
        this.addresses = addresses;
        this.holds = holds;
        this.history = history;
        this.lineHistory = lineHistory;
        this.cancellations = cancellations;
        this.shortages = shortages;
        this.projections = projections;
        this.shipments = shipments;
        this.shipmentLines = shipmentLines;
        this.strategies = strategies;
        this.runs = runs;
        this.batches = batches;
        this.works = works;
        this.pickLines = pickLines;
        this.containers = containers;
        this.confirmations = confirmations;
        this.serials = serials;
        this.shorts = shorts;
        this.handoffs = handoffs;
        this.exceptions = exceptions;
        this.workHistory = workHistory;
        this.commands = commands;
    }

    // ------------------------------------------------------------------ outbound orders

    public PageResponse<Map<String, Object>> orders(String tenant, String status, String facility, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(orders.search(t, parse(OutboundOrder.Status.class, status, "status"), upper(facility), like(q),
                Paging.of(page, size, NEWEST)), this::summary);
    }

    public Map<String, Object> order(String tenant, String number) {
        String t = tenants.read(tenant).tenantId();
        return detail(orders.findByTenantIdAndOutboundNumber(t, number).orElseThrow(() -> new ApiException.NotFound("Outbound order", number)));
    }

    public Map<String, Object> orderById(long id) {
        return detail(orders.findById(id).orElseThrow());
    }

    Map<String, Object> summary(OutboundOrder o) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", o.getId());
        v.put("outboundNumber", o.getOutboundNumber());
        v.put("status", o.getStatus().name());
        v.put("orderNumber", o.getSourceOrderRef());
        v.put("fulfillmentNumber", o.getFulfillmentRef());
        v.put("sourceSystem", o.getSourceSystem());
        v.put("facilityCode", o.getFacilityRef());
        v.put("ownerCode", o.getOwnerRef());
        v.put("customerCode", o.getDestinationRef());
        v.put("channelCode", o.getChannelCode());
        v.put("orderType", o.getOrderType());
        v.put("serviceLevel", o.getServiceLevel());
        v.put("priority", o.getPriority());
        v.put("shipBy", o.getShipBy());
        v.put("onHold", holds.existsByTenantIdAndOrderIdAndStatus(o.getTenantId(), o.getId(), OutboundHold.Status.ACTIVE));
        v.put("createdAt", o.getCreatedAt());
        v.put("updatedAt", o.getUpdatedAt());
        v.put("version", o.version());
        return v;
    }

    Map<String, Object> detail(OutboundOrder o) {
        String t = o.getTenantId();
        Map<String, Object> v = summary(o);
        v.put("sourceCommandId", o.getSourceCommandId() == null ? null : OutboundJournal.uuid(o.getSourceCommandId()).toString());
        v.put("comment", o.getComment());
        for (OutboundAddress a : addresses.findByTenantIdAndOrderIdOrderById(t, o.getId())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("recipient", a.getRecipient());
            m.put("line1", a.getLine1());
            m.put("line2", a.getLine2());
            m.put("city", a.getCity());
            m.put("subdivision", a.getSubdivision());
            m.put("postalCode", a.getPostalCode());
            m.put("countryCode", a.getCountryCode());
            v.put("shipTo", m);
        }
        List<OutboundLine> ls = lines.findByTenantIdAndOrderIdOrderByLineNumber(t, o.getId());
        List<Long> lineIds = ls.stream().map(OutboundLine::getId).toList();
        Map<Long, List<AllocationProjection>> alloc = projections.findByTenantIdAndLineIdInOrderById(t, lineIds).stream()
                .collect(Collectors.groupingBy(AllocationProjection::getLineId));
        Map<Long, Integer> lineNo = new HashMap<>();
        Map<Long, Long> lineOfPick = new HashMap<>();
        pickLines.findByTenantIdAndOutboundOrderRefOrderById(t, o.getId()).stream().filter(PickLine::isSerialRequired).forEach(p -> lineOfPick.put(p.getId(), p.getOutboundLineRef()));
        Map<Long, List<String>> unitsByLine = new HashMap<>();
        if (!lineOfPick.isEmpty()) {
            List<PickConfirmation> picks = confirmations.findByTenantIdAndPickLineIdInOrderById(t, lineOfPick.keySet());
            Map<Long, List<String>> units = serials.byConfirmation(t, picks.stream().map(PickConfirmation::getId).toList());
            picks.forEach(c -> unitsByLine.computeIfAbsent(lineOfPick.get(c.getPickLineId()), k -> new ArrayList<>()).addAll(units.getOrDefault(c.getId(), List.of())));
        }
        List<Map<String, Object>> lv = new ArrayList<>();
        for (OutboundLine l : ls) {
            lineNo.put(l.getId(), l.getLineNumber());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", l.getId());
            m.put("lineNumber", l.getLineNumber());
            m.put("orderLineNumber", l.getOrderLineNumber());
            m.put("itemCode", l.getItemRef());
            m.put("status", l.getStatus().name());
            m.put("baseUom", l.getBaseUom());
            m.put("requested", OutboundState.norm(l.getRequestedQty()));
            m.put("picked", OutboundState.norm(l.getPickedQty()));
            m.put("short", OutboundState.norm(l.getShortQty()));
            m.put("cancelled", OutboundState.norm(l.getCancelledQty()));
            m.put("shipped", OutboundState.norm(l.getShippedQty()));
            m.put("open", OutboundState.norm(OutboundState.open(l)));
            m.put("serialNumbers", unitsByLine.getOrDefault(l.getId(), List.of()));
            m.put("orderUom", l.getUomCode());
            m.put("baseUnitsPerUom", OutboundState.norm(l.getBaseUnitsPerUom()));
            m.put("requestedInOrderUnits", OutboundState.toOrderUnits(l, l.getRequestedQty()));
            m.put("allocationKey", l.getAllocationKey());
            m.put("allocation", alloc.getOrDefault(l.getId(), List.of()).stream().map(a -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("allocationKey", a.getAllocationKey());
                x.put("status", a.getStatus());
                x.put("reserved", OutboundState.norm(a.getAllocatedQty()));
                x.put("issued", OutboundState.norm(a.getConsumedQty()));
                x.put("released", OutboundState.norm(a.getReleasedQty()));
                x.put("updatedAt", a.getUpdatedAt());
                return x;
            }).toList());
            lv.add(m);
        }
        v.put("lines", lv);
        v.put("holds", holds.findByTenantIdAndOrderIdOrderById(t, o.getId()).stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("holdType", h.getHoldType());
            m.put("reasonCode", h.getReasonCode());
            m.put("status", h.getStatus().name());
            m.put("comment", h.getComment());
            m.put("placedAt", h.getCreatedAt());
            m.put("placedBy", h.getCreatedBy());
            m.put("releasedAt", h.getReleasedAt());
            return m;
        }).toList());
        v.put("cancellations", cancellations.findByTenantIdAndLineIdInOrderById(t, lineIds).stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", lineNo.get(c.getLineId()));
            m.put("quantity", OutboundState.norm(c.getQuantity()));
            m.put("reasonCode", c.getReasonCode());
            m.put("status", c.getStatus().name());
            m.put("comment", c.getComment());
            m.put("at", c.getCreatedAt());
            m.put("by", c.getCreatedBy());
            return m;
        }).toList());
        v.put("shortages", shortages.findByTenantIdAndLineIdInOrderById(t, lineIds).stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", lineNo.get(s.getLineId()));
            m.put("quantity", OutboundState.norm(s.getShortageQty()));
            m.put("reasonCode", s.getReasonCode());
            m.put("status", s.getStatus().name());
            m.put("resolution", s.getResolutionCode());
            m.put("at", s.getCreatedAt());
            return m;
        }).toList());
        // picking: runs, their work (in walk order) and containers
        List<Map<String, Object>> rv = new ArrayList<>();
        for (PickRun r : runs.findByTenantIdAndOutboundOrderRefOrderById(t, o.getId())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("runNumber", r.getRunNumber());
            m.put("status", r.getStatus().name());
            m.put("strategy", strategies.findById(r.getStrategyId()).map(PickStrategy::getCode).orElse(null));
            m.put("startedAt", r.getStartedAt());
            m.put("completedAt", r.getCompletedAt());
            List<Long> batchIds = batches.findByTenantIdAndRunIdOrderById(t, r.getId()).stream().map(PickBatch::getId).toList();
            List<PickWork> ws = batchIds.isEmpty() ? List.of() : works.findByTenantIdAndBatchIdInOrderBySequenceNo(t, batchIds);
            m.put("work", ws.stream().map(this::workSummary).toList());
            List<PickContainer> cs = containers.findByTenantIdAndRunIdOrderById(t, r.getId());
            Map<Long, PickHandoff> handed = cs.isEmpty() ? Map.of() : handoffs.findByTenantIdAndContainerIdInOrderById(t,
                    cs.stream().map(PickContainer::getId).toList()).stream().collect(Collectors.toMap(PickHandoff::getContainerId, h -> h, (a, b) -> b));
            m.put("containers", cs.stream().map(c -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("barcode", c.getBarcode());
                x.put("containerType", c.getContainerType());
                x.put("status", c.getStatus().name());
                x.put("picks", confirmations.findByTenantIdAndContainerIdOrderById(t, c.getId()).size());
                PickHandoff h = handed.get(c.getId());
                x.put("stagedAt", h == null ? null : h.getDestinationLocationRef());
                x.put("handedAt", h == null ? null : h.getHandedAt());
                return x;
            }).toList());
            rv.add(m);
        }
        v.put("pickRuns", rv);
        v.put("inventoryCommands", commands.findByTenantIdAndOutboundOrderRefOrderById(t, o.getId()).stream().map(c -> command(c, lineNo)).toList());
        v.put("shipments", shipments.findByTenantIdAndOrderIdOrderById(t, o.getId()).stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("shipmentNumber", s.getShipmentRef());
            m.put("status", s.getStatus());
            m.put("carrierCode", s.getCarrierRef());
            m.put("trackingNumber", s.getTrackingNumber());
            m.put("shippedAt", s.getShippedAt());
            m.put("lines", shipmentLines.findByTenantIdAndOrderIdOrderById(t, o.getId()).stream().filter(x -> x.getShipmentId().equals(s.getId()))
                    .map(x -> Map.<String, Object>of("lineNumber", lineNo.getOrDefault(x.getLineId(), 0), "quantity", OutboundState.norm(x.getQuantityDelta())))
                    .toList());
            return m;
        }).toList());
        v.put("history", history.findByTenantIdAndOrderIdOrderById(t, o.getId()).stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", h.getFromStatus());
            m.put("to", h.getToStatus());
            m.put("reasonCode", h.getReasonCode());
            m.put("comment", h.getComment());
            m.put("at", h.getOccurredAt());
            m.put("by", h.getCreatedBy());
            return m;
        }).toList());
        v.put("lineHistory", lineHistory.findByTenantIdAndLineIdInOrderById(t, lineIds).stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", lineNo.get(h.getLineId()));
            m.put("from", h.getFromStatus());
            m.put("to", h.getToStatus());
            m.put("at", h.getOccurredAt());
            return m;
        }).toList());
        return v;
    }

    Map<String, Object> command(PickInventoryCommand c, Map<Long, Integer> lineNo) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("commandId", OutboundJournal.uuid(c.getCommandUuid()).toString());
        m.put("type", c.getCommandType().name());
        m.put("status", c.getStatus().name());
        m.put("lineNumber", lineNo == null ? null : lineNo.get(c.getOutboundLineRef()));
        m.put("allocationKey", c.getAllocationKey());
        m.put("balanceId", c.getBalanceRef());
        m.put("quantity", OutboundState.norm(c.getQuantity()));
        m.put("onBehalfOf", c.getOnBehalfOf());
        m.put("attempts", c.getAttempts());
        m.put("lastError", c.getLastError());
        m.put("nextAttemptAt", c.getNextAttemptAt());
        m.put("createdAt", c.getCreatedAt());
        m.put("completedAt", c.getCompletedAt());
        return m;
    }

    // ------------------------------------------------------------------ pick work

    /** Pick work, most urgent first. mine=true: the caller's own work; status OPEN shows what is free to take. */
    public PageResponse<Map<String, Object>> works(String tenant, String status, String facility, String worker, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(works.search(t, parse(PickWork.Status.class, status, "status"), upper(facility), blankToNull(worker), like(q),
                Paging.of(page, size, Sort.unsorted())), this::workSummary);
    }

    Map<String, Object> workSummary(PickWork w) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", w.getId());
        v.put("workNumber", w.getWorkNumber());
        v.put("status", w.getStatus().name());
        v.put("facilityCode", w.getFacilityRef());
        v.put("location", w.getSourceLocationRef());
        v.put("sequence", w.getSequenceNo());
        v.put("priority", w.getPriority());
        v.put("worker", w.getWorkerSubject());
        v.put("assignedAt", w.getAssignedAt());
        v.put("completedAt", w.getCompletedAt());
        List<PickLine> ls = pickLines.findByTenantIdAndWorkIdOrderById(w.getTenantId(), w.getId());
        v.put("lines", ls.size());
        v.put("openLines", ls.stream().filter(p -> OutboundState.open(p).signum() > 0 && p.getStatus() != PickLine.Status.CANCELLED).count());
        if (!ls.isEmpty()) {
            v.put("outboundNumber", orders.findById(ls.get(0).getOutboundOrderRef()).map(OutboundOrder::getOutboundNumber).orElse(null));
        }
        v.put("version", w.version());
        return v;
    }

    public Map<String, Object> work(String tenant, String workNumber) {
        String t = tenants.read(tenant).tenantId();
        return workDetail(works.findByTenantIdAndWorkNumber(t, workNumber).orElseThrow(() -> new ApiException.NotFound("Pick work", workNumber)));
    }

    public Map<String, Object> workById(long id) {
        return workDetail(works.findById(id).orElseThrow());
    }

    Map<String, Object> workDetail(PickWork w) {
        String t = w.getTenantId();
        Map<String, Object> v = workSummary(w);
        PickBatch b = batches.findById(w.getBatchId()).orElseThrow();
        PickRun r = runs.findById(b.getRunId()).orElseThrow();
        v.put("runNumber", r.getRunNumber());
        v.put("runStatus", r.getStatus().name());
        OutboundOrder o = orders.findById(r.getOutboundOrderRef()).orElseThrow();
        v.put("outboundNumber", o.getOutboundNumber());
        v.put("orderStatus", o.getStatus().name());
        v.put("onHold", holds.existsByTenantIdAndOrderIdAndStatus(t, o.getId(), OutboundHold.Status.ACTIVE));
        v.put("defaultContainerType", strategies.findById(r.getStrategyId()).map(PickStrategy::getContainerType).orElse("TOTE"));
        List<PickLine> ls = pickLines.findByTenantIdAndWorkIdOrderById(t, w.getId());
        List<Long> ids = ls.stream().map(PickLine::getId).toList();
        Map<Long, String> boxes = new HashMap<>();
        containers.findByTenantIdAndRunIdOrderById(t, r.getId()).forEach(c -> boxes.put(c.getId(), c.getBarcode()));
        v.put("pickLines", ls.stream().map(p -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("orderLineNumber", p.getOrderLineNumber());
            m.put("itemCode", p.getItemRef());
            m.put("ownerCode", p.getOwnerRef());
            m.put("location", p.getLocationRef());
            m.put("lotCode", p.getLotCode());
            m.put("lpn", p.getLpn());
            m.put("serialRequired", p.isSerialRequired());
            m.put("uom", p.getUom());
            m.put("expected", OutboundState.norm(p.getExpectedQty()));
            m.put("picked", OutboundState.norm(p.getPickedQty()));
            m.put("short", OutboundState.norm(p.getShortQty()));
            m.put("open", OutboundState.norm(OutboundState.open(p)));
            m.put("status", p.getStatus().name());
            m.put("balanceId", p.getBalanceRef());
            m.put("allocationKey", p.getAllocationKey());
            return m;
        }).toList());
        List<PickConfirmation> picks = ids.isEmpty() ? List.of() : confirmations.findByTenantIdAndPickLineIdInOrderById(t, ids);
        Map<Long, List<String>> units = serials.byConfirmation(t, picks.stream().map(PickConfirmation::getId).toList());
        v.put("confirmations", picks.stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.getId());
            m.put("serialNumbers", units.getOrDefault(c.getId(), List.of()));
            m.put("serialsRefused", c.getStatus() == PickConfirmation.Status.FAILED
                    && commands.findByTenantIdAndConfirmationId(t, c.getId()).map(PickSerials::refused).orElse(false));
            m.put("pickLineId", c.getPickLineId());
            m.put("quantity", OutboundState.norm(c.getQty()));
            m.put("container", boxes.get(c.getContainerId()));
            m.put("status", c.getStatus().name());
            m.put("at", c.getConfirmedAt());
            m.put("by", c.getCreatedBy());
            return m;
        }).toList());
        v.put("shortPicks", ids.isEmpty() ? List.of() : shorts.findByTenantIdAndPickLineIdInOrderById(t, ids).stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pickLineId", s.getPickLineId());
            m.put("quantity", OutboundState.norm(s.getQty()));
            m.put("reasonCode", s.getReasonCode());
            m.put("status", s.getStatus().name());
            m.put("comment", s.getComment());
            m.put("at", s.getCreatedAt());
            m.put("by", s.getCreatedBy());
            return m;
        }).toList());
        v.put("exceptions", exceptions.findByTenantIdAndWorkIdInOrderById(t, List.of(w.getId())).stream().map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pickLineId", e.getPickLineId());
            m.put("reasonCode", e.getReasonCode());
            m.put("detail", e.getDetail());
            m.put("status", e.getStatus().name());
            m.put("at", e.getCreatedAt());
            m.put("resolvedAt", e.getResolvedAt());
            return m;
        }).toList());
        v.put("history", workHistory.findByTenantIdAndWorkIdInOrderById(t, List.of(w.getId())).stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", h.getFromStatus());
            m.put("to", h.getToStatus());
            m.put("reasonCode", h.getReasonCode());
            m.put("by", h.getActorSubject());
            m.put("at", h.getOccurredAt());
            return m;
        }).toList());
        v.put("openContainers", containers.findByTenantIdAndRunIdOrderById(t, r.getId()).stream()
                .filter(c -> c.getStatus() == PickContainer.Status.OPEN).map(PickContainer::getBarcode).toList());
        return v;
    }

    // ------------------------------------------------------------------ follow-up lists, dashboard

    public PageResponse<Map<String, Object>> failedCommands(String tenant, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(commands.findByTenantIdAndStatus(t, PickInventoryCommand.Status.FAILED, Paging.of(page, size, NEWEST)), c -> {
            Map<String, Object> m = command(c, null);
            OutboundOrder o = orders.findById(c.getOutboundOrderRef()).orElse(null);
            m.put("outboundNumber", o == null ? null : o.getOutboundNumber());
            lines.findById(c.getOutboundLineRef()).ifPresent(l -> m.put("lineNumber", l.getLineNumber()));
            return m;
        });
    }

    public Map<String, Object> dashboard(String tenant) {
        String t = tenants.read(tenant).tenantId();
        Map<String, Object> v = new LinkedHashMap<>();
        Map<String, Object> o = new LinkedHashMap<>();
        for (OutboundOrder.Status s : OutboundOrder.Status.values()) {
            o.put(s.name(), orders.countByTenantIdAndStatus(t, s));
        }
        v.put("outboundOrders", o);
        v.put("activeHolds", holds.countByTenantIdAndStatus(t, OutboundHold.Status.ACTIVE));
        Map<String, Object> w = new LinkedHashMap<>();
        for (PickWork.Status s : PickWork.Status.values()) {
            w.put(s.name(), works.countByTenantIdAndStatus(t, s));
        }
        v.put("pickWork", w);
        v.put("openPickExceptions", exceptions.countByTenantIdAndStatus(t, PickException.Status.OPEN));
        Map<String, Object> c = new LinkedHashMap<>();
        for (PickInventoryCommand.Status s : PickInventoryCommand.Status.values()) {
            c.put(s.name(), commands.countByTenantIdAndStatus(t, s));
        }
        v.put("inventoryCommands", c);
        return v;
    }

    // ------------------------------------------------------------------ helpers

    static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ApiException.BadRequest("INVALID_FILTER", field + " must be one of " + java.util.Arrays.toString(type.getEnumConstants()));
        }
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String like(String s) {
        return s == null || s.isBlank() ? null : "%" + s.trim().toLowerCase(Locale.ROOT) + "%";
    }
}
