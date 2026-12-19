package com.rollingstone.scm.inbound.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.inbound.asn.AsnCancellation;
import com.rollingstone.scm.inbound.asn.AsnHandlingUnit;
import com.rollingstone.scm.inbound.asn.AsnHeader;
import com.rollingstone.scm.inbound.asn.AsnHuContent;
import com.rollingstone.scm.inbound.asn.AsnLine;
import com.rollingstone.scm.inbound.asn.AsnOrder;
import com.rollingstone.scm.inbound.asn.AsnReceiptProjection;
import com.rollingstone.scm.inbound.asn.AsnStatusHistory;
import com.rollingstone.scm.inbound.common.error.ApiException;
import com.rollingstone.scm.inbound.common.web.PageResponse;
import com.rollingstone.scm.inbound.common.web.Paging;
import com.rollingstone.scm.inbound.model.InboundOrderType;
import com.rollingstone.scm.inbound.receiving.InboundOrder;
import com.rollingstone.scm.inbound.receiving.InboundOrderLine;
import com.rollingstone.scm.inbound.receiving.PutawayConfirmation;
import com.rollingstone.scm.inbound.receiving.PutawayWork;
import com.rollingstone.scm.inbound.receiving.Receipt;
import com.rollingstone.scm.inbound.receiving.ReceiptCommand;
import com.rollingstone.scm.inbound.receiving.ReceiptDiscrepancy;
import com.rollingstone.scm.inbound.receiving.ReceiptHu;
import com.rollingstone.scm.inbound.receiving.ReceiptHuContent;
import com.rollingstone.scm.inbound.receiving.ReceiptLine;
import com.rollingstone.scm.inbound.receiving.ReceiptStatusHistory;
import com.rollingstone.scm.inbound.tenant.TenantContext;

/** Every read of the inbound API and UI: lists, details, the follow-up lists and the dashboard counts. */
@Service
@Transactional(readOnly = true)
public class InboundQueries {

    private static final Sort NEWEST = Sort.by(Sort.Direction.DESC, "id");

    private final TenantContext tenants;
    private final AsnHeader.Repository asns;
    private final AsnOrder.Repository asnOrders;
    private final AsnLine.Repository asnLines;
    private final AsnHandlingUnit.Repository asnUnits;
    private final AsnHuContent.Repository asnContents;
    private final AsnStatusHistory.Repository asnHistory;
    private final AsnReceiptProjection.Repository projections;
    private final AsnCancellation.Repository asnCancellations;
    private final InboundOrderType.Repository types;
    private final InboundOrder.Repository orders;
    private final InboundOrderLine.Repository orderLines;
    private final Receipt.Repository receipts;
    private final ReceiptLine.Repository lines;
    private final ReceiptHu.Repository hus;
    private final ReceiptHuContent.Repository huContents;
    private final ReceiptCommand.Repository commands;
    private final ReceiptDiscrepancy.Repository discrepancies;
    private final ReceiptStatusHistory.Repository receiptHistory;
    private final PutawayWork.Repository works;
    private final PutawayConfirmation.Repository confirmations;

    public InboundQueries(TenantContext tenants, AsnHeader.Repository asns, AsnOrder.Repository asnOrders, AsnLine.Repository asnLines,
                          AsnHandlingUnit.Repository asnUnits, AsnHuContent.Repository asnContents, AsnStatusHistory.Repository asnHistory,
                          AsnReceiptProjection.Repository projections, AsnCancellation.Repository asnCancellations,
                          InboundOrderType.Repository types, InboundOrder.Repository orders, InboundOrderLine.Repository orderLines,
                          Receipt.Repository receipts, ReceiptLine.Repository lines, ReceiptHu.Repository hus,
                          ReceiptHuContent.Repository huContents, ReceiptCommand.Repository commands,
                          ReceiptDiscrepancy.Repository discrepancies, ReceiptStatusHistory.Repository receiptHistory,
                          PutawayWork.Repository works, PutawayConfirmation.Repository confirmations) {
        this.tenants = tenants;
        this.asns = asns;
        this.asnOrders = asnOrders;
        this.asnLines = asnLines;
        this.asnUnits = asnUnits;
        this.asnContents = asnContents;
        this.asnHistory = asnHistory;
        this.projections = projections;
        this.asnCancellations = asnCancellations;
        this.types = types;
        this.orders = orders;
        this.orderLines = orderLines;
        this.receipts = receipts;
        this.lines = lines;
        this.hus = hus;
        this.huContents = huContents;
        this.commands = commands;
        this.discrepancies = discrepancies;
        this.receiptHistory = receiptHistory;
        this.works = works;
        this.confirmations = confirmations;
    }

    // ------------------------------------------------------------------ ASNs

    public PageResponse<Map<String, Object>> asns(String tenant, String status, String supplier, String facility, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(asns.search(t, parse(AsnHeader.Status.class, status, "status"), blank(supplier), blank(facility), like(q),
                Paging.of(page, size, NEWEST)), this::asnSummary);
    }

    public Map<String, Object> asn(String tenant, String number) {
        String t = tenants.read(tenant).tenantId();
        return asnDetail(asns.findByTenantIdAndAsnNumber(t, number).orElseThrow(() -> new ApiException.NotFound("ASN", number)));
    }

    public Map<String, Object> asnById(long id) {
        return asnDetail(asns.findById(id).orElseThrow());
    }

    Map<String, Object> asnSummary(AsnHeader a) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", a.getId());
        v.put("asnNumber", a.getAsnNumber());
        v.put("status", a.getStatus().name());
        v.put("revision", a.getRevision());
        v.put("supplierCode", a.getSupplierRef());
        v.put("supplierSiteCode", a.getSupplierSiteRef());
        v.put("facilityCode", a.getDestinationFacilityRef());
        v.put("carrierCode", a.getCarrierRef());
        v.put("shipmentReference", a.getShipmentReference());
        v.put("transportMode", a.getTransportMode());
        v.put("shippedAt", a.getShippedAt());
        v.put("expectedArrival", a.getExpectedArrival());
        v.put("createdAt", a.getCreatedAt());
        v.put("createdBy", a.getCreatedBy());
        v.put("updatedAt", a.getUpdatedAt());
        v.put("version", a.version());
        return v;
    }

    private Map<String, Object> asnDetail(AsnHeader a) {
        String t = a.getTenantId();
        Map<String, Object> v = asnSummary(a);
        Map<Long, String> poByOrder = new HashMap<>();
        List<Map<String, Object>> pos = new ArrayList<>();
        for (AsnOrder o : asnOrders.findByTenantIdAndAsnIdOrderById(t, a.getId())) {
            poByOrder.put(o.getId(), o.getPoNumber());
            pos.add(Map.of("poNumber", o.getPoNumber(), "poRevision", o.getPoRevision()));
        }
        v.put("purchaseOrders", pos);
        Map<Long, BigDecimal> received = new HashMap<>();
        projections.findByTenantIdAndAsnId(t, a.getId()).forEach(p -> received.merge(p.getAsnLineId(), p.getQuantityDelta(), BigDecimal::add));
        Map<Long, Integer> lineNo = new HashMap<>();
        List<Map<String, Object>> ls = new ArrayList<>();
        for (AsnLine l : asnLines.findByTenantIdAndAsnIdOrderByLineNumber(t, a.getId())) {
            lineNo.put(l.getId(), l.getLineNumber());
            BigDecimal got = received.getOrDefault(l.getId(), BigDecimal.ZERO);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", l.getLineNumber());
            m.put("poNumber", poByOrder.get(l.getAsnOrderId()));
            m.put("poLineNumber", l.getPoLineRef());
            m.put("scheduleNumber", l.getPoScheduleRef());
            m.put("itemCode", l.getItemRef());
            m.put("shippedQty", plain(l.getShippedQty()));
            m.put("receivedQty", plain(got));
            m.put("openQty", plain(l.getShippedQty().subtract(got).max(BigDecimal.ZERO)));
            m.put("uomCode", l.getUomCode());
            m.put("lotCode", l.getLotCode());
            m.put("expiryDate", l.getExpiryDate());
            m.put("originCountry", l.getOriginCountry());
            ls.add(m);
        }
        v.put("lines", ls);
        List<AsnHandlingUnit> us = asnUnits.findByTenantIdAndAsnIdOrderById(t, a.getId());
        Map<Long, String> codes = new HashMap<>();
        us.forEach(u -> codes.put(u.getId(), u.getPackageCode()));
        List<AsnHuContent> cs = asnContents.findByTenantIdAndAsnId(t, a.getId());
        v.put("packages", us.stream().map(u -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("packageCode", u.getPackageCode());
            m.put("sscc", u.getSscc());
            m.put("packageType", u.getPackageType());
            m.put("parentPackageCode", u.getParentId() == null ? null : codes.get(u.getParentId()));
            m.put("grossWeight", plain(u.getGrossWeight()));
            m.put("weightUom", u.getWeightUom());
            m.put("contents", cs.stream().filter(c -> c.getHuId().equals(u.getId()))
                    .map(c -> Map.of("lineNumber", lineNo.get(c.getAsnLineId()), "quantity", plain(c.getQuantity()))).toList());
            return m;
        }).toList());
        v.put("history", asnHistory.findByTenantIdAndAsnIdOrderById(t, a.getId()).stream().map(h -> history(h.getFromStatus(), h.getToStatus(),
                h.getReasonCode(), h.getChangedAt(), h.getCreatedBy())).toList());
        v.put("cancellations", asnCancellations.findByTenantIdAndAsnIdOrderById(t, a.getId()).stream().map(c -> Map.of("revision", c.getRevision(),
                "reasonCode", c.getReasonCode(), "requestedAt", c.getRequestedAt(), "by", c.getCreatedBy())).toList());
        v.put("inboundOrders", orders.findByTenantIdAndSourceTypeAndSourceRefOrderById(t, InboundOrder.SourceType.ASN, a.getId()).stream()
                .map(o -> Map.of("inboundNumber", o.getInboundNumber(), "status", o.getStatus().name())).toList());
        return v;
    }

    // ------------------------------------------------------------------ inbound orders

    public PageResponse<Map<String, Object>> orders(String tenant, String status, String facility, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(orders.search(t, parse(InboundOrder.Status.class, status, "status"), blank(facility), like(q),
                Paging.of(page, size, NEWEST)), this::orderSummary);
    }

    public Map<String, Object> order(String tenant, String number) {
        String t = tenants.read(tenant).tenantId();
        return orderDetail(orders.findByTenantIdAndInboundNumber(t, number).orElseThrow(() -> new ApiException.NotFound("Inbound order", number)));
    }

    public Map<String, Object> orderById(long id) {
        return orderDetail(orders.findById(id).orElseThrow());
    }

    Map<String, Object> orderSummary(InboundOrder o) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", o.getId());
        v.put("inboundNumber", o.getInboundNumber());
        v.put("status", o.getStatus().name());
        v.put("orderTypeCode", types.findById(o.getOrderTypeId()).map(InboundOrderType::getCode).orElse(null));
        v.put("facilityCode", o.getFacilityRef());
        v.put("sourceType", o.getSourceType().name());
        v.put("sourceNumber", o.getSourceNumber());
        v.put("supplierCode", o.getSupplierRef());
        v.put("expectedAt", o.getExpectedAt());
        v.put("createdAt", o.getCreatedAt());
        v.put("createdBy", o.getCreatedBy());
        v.put("updatedAt", o.getUpdatedAt());
        v.put("version", o.version());
        return v;
    }

    private Map<String, Object> orderDetail(InboundOrder o) {
        String t = o.getTenantId();
        Map<String, Object> v = orderSummary(o);
        types.findById(o.getOrderTypeId()).ifPresent(ty -> {
            v.put("requiresAsn", ty.isRequiresAsn());
            v.put("putawayRequired", ty.isPutawayRequired());
        });
        v.put("lines", orderLines.findByTenantIdAndOrderIdOrderByLineNumber(t, o.getId()).stream().map(l -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", l.getLineNumber());
            m.put("itemCode", l.getItemRef());
            m.put("ownerCode", l.getOwnerRef());
            m.put("poNumber", l.getPoNumber());
            m.put("poLineNumber", l.getPoLineRef());
            m.put("scheduleNumber", l.getPoScheduleRef());
            m.put("expectedQty", plain(l.getExpectedQty()));
            m.put("receivedQty", plain(l.getReceivedQty()));
            m.put("openQty", plain(l.getExpectedQty().subtract(l.getReceivedQty()).max(BigDecimal.ZERO)));
            m.put("overReceiptPct", plain(l.getOverReceiptPct()));
            m.put("uomCode", l.getUomCode());
            m.put("baseUnitsPerUom", plain(l.getBaseUnitsPerUom()));
            return m;
        }).toList());
        v.put("receipts", receipts.findByTenantIdAndOrderIdOrderById(t, o.getId()).stream()
                .map(r -> Map.of("receiptNumber", r.getReceiptNumber(), "status", r.getStatus().name(), "openedAt", r.getOpenedAt())).toList());
        return v;
    }

    // ------------------------------------------------------------------ receipts

    public PageResponse<Map<String, Object>> receipts(String tenant, String status, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(receipts.search(t, parse(Receipt.Status.class, status, "status"), like(q), Paging.of(page, size, NEWEST)), this::receiptSummary);
    }

    public Map<String, Object> receipt(String tenant, String number) {
        String t = tenants.read(tenant).tenantId();
        return receiptDetail(receipts.findByTenantIdAndReceiptNumber(t, number).orElseThrow(() -> new ApiException.NotFound("Receipt", number)));
    }

    public Map<String, Object> receiptById(long id) {
        return receiptDetail(receipts.findById(id).orElseThrow());
    }

    Map<String, Object> receiptSummary(Receipt r) {
        Map<String, Object> v = new LinkedHashMap<>();
        InboundOrder o = orders.findById(r.getOrderId()).orElseThrow();
        v.put("id", r.getId());
        v.put("receiptNumber", r.getReceiptNumber());
        v.put("status", r.getStatus().name());
        v.put("inboundNumber", o.getInboundNumber());
        v.put("facilityCode", o.getFacilityRef());
        v.put("sourceNumber", o.getSourceNumber());
        v.put("dockCode", r.getDockRef());
        v.put("openedAt", r.getOpenedAt());
        v.put("closedAt", r.getClosedAt());
        v.put("createdBy", r.getCreatedBy());
        v.put("version", r.version());
        return v;
    }

    private Map<String, Object> receiptDetail(Receipt r) {
        String t = r.getTenantId();
        Map<String, Object> v = receiptSummary(r);
        List<ReceiptLine> ls = lines.findByTenantIdAndReceiptIdOrderByLineNumber(t, r.getId());
        List<Long> ids = ls.stream().map(ReceiptLine::getId).toList();
        List<ReceiptCommand> cmds = ids.isEmpty() ? List.of() : commands.findByTenantIdAndReceiptLineIdIn(t, ids);
        List<ReceiptDiscrepancy> ds = ids.isEmpty() ? List.of() : discrepancies.findByTenantIdAndReceiptLineIdIn(t, ids);
        Map<Long, InboundOrderLine> ols = new HashMap<>();
        orderLines.findByTenantIdAndOrderIdOrderByLineNumber(t, r.getOrderId()).forEach(l -> ols.put(l.getId(), l));
        List<ReceiptHu> units = hus.findByTenantIdAndReceiptIdOrderById(t, r.getId());
        List<ReceiptHuContent> unitContents = huContents.findByTenantIdAndReceiptId(t, r.getId());
        Map<Long, Integer> lineNo = new HashMap<>();
        v.put("lines", ls.stream().map(l -> {
            lineNo.put(l.getId(), l.getLineNumber());
            InboundOrderLine ol = ols.get(l.getOrderLineId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", l.getLineNumber());
            m.put("orderLineNumber", ol.getLineNumber());
            m.put("itemCode", ol.getItemRef());
            m.put("quantity", plain(l.getActualQty()));
            m.put("acceptedQty", plain(l.getAcceptedQty()));
            m.put("rejectedQty", plain(l.getRejectedQty()));
            m.put("uomCode", ol.getUomCode());
            m.put("lotCode", l.getLotCode());
            m.put("expiresOn", l.getExpiresOn());
            m.put("receivingLocationCode", l.getReceivingLocationRef());
            m.put("lpn", unitContents.stream().filter(c -> c.getReceiptLineId().equals(l.getId())).findFirst()
                    .flatMap(c -> units.stream().filter(u -> u.getId().equals(c.getHuId())).findFirst()).map(ReceiptHu::getLpn).orElse(null));
            m.put("status", l.getStatus().name());
            m.put("commands", cmds.stream().filter(c -> c.getReceiptLineId().equals(l.getId())).map(this::command).toList());
            return m;
        }).toList());
        v.put("commandSummary", summarize(cmds));
        v.put("discrepancies", ds.stream().map(d -> discrepancy(d, lineNo.get(d.getReceiptLineId()), r.getReceiptNumber())).toList());
        v.put("putawayTasks", works.findByTenantIdAndReceiptIdOrderById(t, r.getId()).stream().map(this::taskSummary).toList());
        v.put("history", receiptHistory.findByTenantIdAndReceiptIdOrderById(t, r.getId()).stream().map(h -> history(h.getFromStatus(), h.getToStatus(),
                h.getReasonCode(), h.getChangedAt(), h.getCreatedBy())).toList());
        return v;
    }

    private Map<String, Object> command(ReceiptCommand c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("commandId", InboundJournal.uuid(c.getCommandId()).toString());
        m.put("target", c.getCommandType() == ReceiptCommand.Type.INVENTORY_RECEIPT ? "INVENTORY" : "PURCHASE_ORDER");
        m.put("commandType", c.getCommandType().name());
        // inventory counts in the item base unit (EA), the purchase order in the order line's unit (CS24)
        m.put("quantityUnit", c.getCommandType() == ReceiptCommand.Type.INVENTORY_RECEIPT ? "STOCK" : "ORDER"); 
        m.put("quantity", plain(c.getQuantity()));
        m.put("status", c.getStatus().name());
        m.put("attempts", c.getAttempts());
        m.put("targetReference", c.getTargetReference());
        m.put("confirmedAt", c.getConfirmedAt());
        m.put("nextAttemptAt", c.getNextAttemptAt());
        m.put("lastError", c.getLastError());
        return m;
    }

    private static Map<String, Object> summarize(List<ReceiptCommand> cmds) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (ReceiptCommand.Status s : ReceiptCommand.Status.values()) {
            m.put(s.name(), cmds.stream().filter(c -> c.getStatus() == s).count());
        }
        return m;
    }

    /** FAILED commands of the tenant: what a supervisor must look at. */
    public PageResponse<Map<String, Object>> failedCommands(String tenant, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(commands.findByTenantIdAndStatus(t, ReceiptCommand.Status.FAILED, Paging.of(page, size, NEWEST)), c -> {
            Map<String, Object> m = command(c);
            lines.findByTenantIdAndId(t, c.getReceiptLineId()).ifPresent(l -> {
                m.put("receiptLineNumber", l.getLineNumber());
                receipts.findByTenantIdAndId(t, l.getReceiptId()).ifPresent(r -> m.put("receiptNumber", r.getReceiptNumber()));
            });
            return m;
        });
    }

    // ------------------------------------------------------------------ putaway and discrepancies

    public PageResponse<Map<String, Object>> tasks(String tenant, String status, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(works.search(t, parse(PutawayWork.Status.class, status, "status"), like(q), Paging.of(page, size, NEWEST)), this::taskSummary);
    }

    public Map<String, Object> task(String tenant, String number) {
        String t = tenants.read(tenant).tenantId();
        return taskDetail(works.findByTenantIdAndWorkNumber(t, number).orElseThrow(() -> new ApiException.NotFound("Putaway task", number)));
    }

    public Map<String, Object> taskByConfirmation(long confirmationId) {
        PutawayConfirmation pc = confirmations.findById(confirmationId).orElseThrow();
        return taskDetail(works.findById(pc.getWorkId()).orElseThrow());
    }

    Map<String, Object> taskSummary(PutawayWork w) {
        String t = w.getTenantId();
        Map<String, Object> v = new LinkedHashMap<>();
        ReceiptLine l = lines.findByTenantIdAndId(t, w.getReceiptLineId()).orElseThrow();
        InboundOrderLine ol = orderLines.findByTenantIdAndId(t, l.getOrderLineId()).orElseThrow();
        v.put("workNumber", w.getWorkNumber());
        v.put("status", w.getStatus().name());
        v.put("receiptNumber", receipts.findById(w.getReceiptId()).map(Receipt::getReceiptNumber).orElse(null));
        v.put("itemCode", ol.getItemRef());
        v.put("uomCode", w.getUomCode());                 // stock unit: known once inventory confirmed the receipt
        v.put("orderUomCode", ol.getUomCode());
        v.put("baseUnitsPerUom", plain(ol.getBaseUnitsPerUom()));
        v.put("lotCode", l.getLotCode());
        v.put("fromLocationCode", w.getSourceLocationRef());
        v.put("toLocationCode", w.getDestinationLocationRef());
        v.put("plannedQty", plain(w.getPlannedQty()));
        v.put("confirmedQty", plain(w.getConfirmedQty()));
        v.put("openQty", plain(w.getPlannedQty().subtract(w.getConfirmedQty())));
        v.put("inventoryBalanceId", w.getBalanceRef());
        v.put("createdAt", w.getCreatedAt());
        v.put("version", w.version());
        return v;
    }

    private Map<String, Object> taskDetail(PutawayWork w) {
        Map<String, Object> v = taskSummary(w);
        v.put("moves", confirmations.findByTenantIdAndWorkIdOrderById(w.getTenantId(), w.getId()).stream().map(pc -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("commandId", InboundJournal.uuid(pc.getCommandId()).toString());
            m.put("quantity", plain(pc.getConfirmedQty()));
            m.put("toLocationCode", pc.getDestinationLocationRef());
            m.put("status", pc.getStatus().name());
            m.put("attempts", pc.getAttempts());
            m.put("inventoryMovementId", pc.getInventoryTransactionRef());
            m.put("confirmedAt", pc.getConfirmedAt());
            m.put("lastError", pc.getLastError());
            m.put("by", pc.getCreatedBy());
            return m;
        }).toList());
        return v;
    }

    public PageResponse<Map<String, Object>> discrepancies(String tenant, String status, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(discrepancies.search(t, parse(ReceiptDiscrepancy.Status.class, status, "status"), Paging.of(page, size, NEWEST)), d -> {
            ReceiptLine l = lines.findByTenantIdAndId(t, d.getReceiptLineId()).orElseThrow();
            Map<String, Object> m = discrepancy(d, l.getLineNumber(), receipts.findById(l.getReceiptId()).map(Receipt::getReceiptNumber).orElse(null));
            m.put("itemCode", orderLines.findByTenantIdAndId(t, l.getOrderLineId()).map(InboundOrderLine::getItemRef).orElse(null));
            return m;
        });
    }

    public Map<String, Object> discrepancy(String tenant, long id) {
        String t = tenants.read(tenant).tenantId();
        ReceiptDiscrepancy d = discrepancies.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Discrepancy", id));
        ReceiptLine l = lines.findByTenantIdAndId(t, d.getReceiptLineId()).orElseThrow();
        return discrepancy(d, l.getLineNumber(), receipts.findById(l.getReceiptId()).map(Receipt::getReceiptNumber).orElse(null));
    }

    private static Map<String, Object> discrepancy(ReceiptDiscrepancy d, Integer lineNumber, String receiptNumber) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("type", d.getDiscrepancyType().name());
        m.put("status", d.getStatus().name());
        m.put("receiptNumber", receiptNumber);
        m.put("receiptLineNumber", lineNumber);
        m.put("expectedQty", plain(d.getExpectedQty()));
        m.put("actualQty", plain(d.getActualQty()));
        m.put("resolutionCode", d.getResolutionCode());
        m.put("createdAt", d.getCreatedAt());
        m.put("updatedBy", d.getUpdatedBy());
        return m;
    }

    // ------------------------------------------------------------------ dashboard

    public Map<String, Object> dashboard(String tenant) {
        String t = tenants.read(tenant).tenantId();
        Map<String, Object> v = new LinkedHashMap<>();
        Map<String, Object> a = new LinkedHashMap<>();
        for (AsnHeader.Status s : AsnHeader.Status.values()) {
            a.put(s.name(), asns.countByTenantIdAndStatus(t, s));
        }
        v.put("asns", a);
        Map<String, Object> o = new LinkedHashMap<>();
        for (InboundOrder.Status s : InboundOrder.Status.values()) {
            o.put(s.name(), orders.countByTenantIdAndStatus(t, s));
        }
        v.put("inboundOrders", o);
        v.put("openReceipts", receipts.countByTenantIdAndStatus(t, Receipt.Status.OPEN));
        Map<String, Object> c = new LinkedHashMap<>();
        for (ReceiptCommand.Status s : ReceiptCommand.Status.values()) {
            c.put(s.name(), commands.countByTenantIdAndStatus(t, s));
        }
        v.put("receiptCommands", c);
        Map<String, Object> p = new LinkedHashMap<>();
        for (PutawayWork.Status s : PutawayWork.Status.values()) {
            p.put(s.name(), works.countByTenantIdAndStatus(t, s));
        }
        v.put("putawayTasks", p);
        v.put("failedMoves", confirmations.countByTenantIdAndStatus(t, PutawayConfirmation.Status.FAILED));
        v.put("openDiscrepancies", discrepancies.countByTenantIdAndStatus(t, ReceiptDiscrepancy.Status.OPEN)
                + discrepancies.countByTenantIdAndStatus(t, ReceiptDiscrepancy.Status.INVESTIGATING));
        return v;
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Object> history(String from, String to, String reason, java.time.Instant at, String by) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", from);
        m.put("to", to);
        m.put("reason", reason);
        m.put("at", at);
        m.put("by", by);
        return m;
    }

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

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    private static String like(String s) {
        return s == null || s.isBlank() ? null : "%" + s.trim().toLowerCase(Locale.ROOT) + "%";
    }

    static String plain(BigDecimal v) {
        return ReceivingService.plain(v);
    }
}
