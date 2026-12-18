package com.rollingstone.scm.purchaseorder.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.purchaseorder.model.PurchaseOrderType;
import com.rollingstone.scm.purchaseorder.order.DeliverySchedule;
import com.rollingstone.scm.purchaseorder.order.PoAcknowledgment;
import com.rollingstone.scm.purchaseorder.order.PoAcknowledgmentLine;
import com.rollingstone.scm.purchaseorder.order.PoApproval;
import com.rollingstone.scm.purchaseorder.order.PoCancellation;
import com.rollingstone.scm.purchaseorder.order.PoCharge;
import com.rollingstone.scm.purchaseorder.order.PoHold;
import com.rollingstone.scm.purchaseorder.order.PoReceiptDiscrepancy;
import com.rollingstone.scm.purchaseorder.order.PoReceiptEvent;
import com.rollingstone.scm.purchaseorder.order.PoRevision;
import com.rollingstone.scm.purchaseorder.order.PoStatusHistory;
import com.rollingstone.scm.purchaseorder.order.PoTaxDetail;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrderAddress;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrderLine;

/**
 * How orders look to clients and in events. Quantities and amounts are plain numbers (12.5, not 12.500000); lines
 * carry their schedules and taxes; the detail view also has approvals, history, revisions, acknowledgments,
 * cancellations, holds, receipts and discrepancies.
 */
@Component
public class OrderViews {

    private final PurchaseOrderType.Repository types;
    private final PurchaseOrderLine.Repository lines;
    private final DeliverySchedule.Repository schedules;
    private final PoTaxDetail.Repository taxes;
    private final PoCharge.Repository charges;
    private final PurchaseOrderAddress.Repository addresses;
    private final PoApproval.Repository approvals;
    private final PoStatusHistory.Repository history;
    private final PoRevision.Repository revisions;
    private final PoAcknowledgment.Repository acks;
    private final PoAcknowledgmentLine.Repository ackLines;
    private final PoCancellation.Repository cancellations;
    private final PoHold.Repository holds;
    private final PoReceiptEvent.Repository receipts;
    private final PoReceiptDiscrepancy.Repository discrepancies;

    public OrderViews(PurchaseOrderType.Repository types, PurchaseOrderLine.Repository lines, DeliverySchedule.Repository schedules,
                      PoTaxDetail.Repository taxes, PoCharge.Repository charges, PurchaseOrderAddress.Repository addresses,
                      PoApproval.Repository approvals, PoStatusHistory.Repository history, PoRevision.Repository revisions,
                      PoAcknowledgment.Repository acks, PoAcknowledgmentLine.Repository ackLines, PoCancellation.Repository cancellations,
                      PoHold.Repository holds, PoReceiptEvent.Repository receipts, PoReceiptDiscrepancy.Repository discrepancies) {
        this.types = types;
        this.lines = lines;
        this.schedules = schedules;
        this.taxes = taxes;
        this.charges = charges;
        this.addresses = addresses;
        this.approvals = approvals;
        this.history = history;
        this.revisions = revisions;
        this.acks = acks;
        this.ackLines = ackLines;
        this.cancellations = cancellations;
        this.holds = holds;
        this.receipts = receipts;
        this.discrepancies = discrepancies;
    }

    /** The header of an order: what lists show. */
    public Map<String, Object> summary(PurchaseOrder po) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", po.getId());
        v.put("poNumber", po.getPoNumber());
        v.put("status", po.getStatus().name());
        v.put("revision", po.getRevisionNumber());
        v.put("orderTypeCode", types.findById(po.getOrderTypeId()).map(PurchaseOrderType::getCode).orElse(null));
        v.put("organizationCode", po.getOrganizationRef());
        v.put("legalEntityCode", po.getLegalEntityRef());
        v.put("supplierCode", po.getSupplierRef());
        v.put("supplierSiteCode", po.getSupplierSiteRef());
        v.put("buyer", po.getBuyerSubject());
        v.put("submittedBy", po.getSubmittedBy());
        v.put("currencyCode", po.getCurrencyCode());
        v.put("paymentTermCode", po.getPaymentTermCode());
        v.put("incotermCode", po.getIncotermCode());
        v.put("orderDate", po.getOrderDate());
        v.put("subtotal", OrderRules.plain(po.getSubtotal()));
        v.put("discountTotal", OrderRules.plain(po.getDiscountTotal()));
        v.put("taxTotal", OrderRules.plain(po.getTaxTotal()));
        v.put("chargeTotal", OrderRules.plain(po.getChargeTotal()));
        v.put("grandTotal", OrderRules.plain(po.getGrandTotal()));
        v.put("version", po.version());
        v.put("createdAt", po.getCreatedAt());
        v.put("createdBy", po.getCreatedBy());
        v.put("updatedAt", po.getUpdatedAt());
        v.put("updatedBy", po.getUpdatedBy());
        return v;
    }

    /** Lines with schedules and taxes. */
    public List<Map<String, Object>> lines(PurchaseOrder po) {
        String t = po.getTenantId();
        Map<Long, List<DeliverySchedule>> sched = schedules.findByTenantIdAndPoIdOrderByPoLineIdAscScheduleNumberAsc(t, po.getId()).stream()
                .collect(Collectors.groupingBy(DeliverySchedule::getPoLineId, LinkedHashMap::new, Collectors.toList()));
        Map<Long, List<PoTaxDetail>> tax = taxes.findByTenantIdAndPoIdOrderById(t, po.getId()).stream()
                .collect(Collectors.groupingBy(PoTaxDetail::getPoLineId));
        List<Map<String, Object>> out = new ArrayList<>();
        for (PurchaseOrderLine l : lines.findByTenantIdAndPoIdOrderByLineNumber(t, po.getId())) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("lineNumber", l.getLineNumber());
            v.put("itemCode", l.getItemRef());
            v.put("supplierSku", l.getSupplierItemRef());
            v.put("description", l.getItemDescription());
            v.put("status", l.getStatus().name());
            v.put("orderedQty", OrderRules.plain(l.getOrderedQty()));
            v.put("cancelledQty", OrderRules.plain(l.getCancelledQty()));
            v.put("receivedQty", OrderRules.plain(l.getReceivedQty()));
            v.put("openQty", OrderRules.plain(l.openQty()));
            v.put("uomCode", l.getUomCode());
            v.put("baseUnitsPerUom", OrderRules.plain(l.getBaseUnitsPerUom()));
            v.put("unitPrice", OrderRules.plain(l.getUnitPrice()));
            v.put("contractUnitPrice", OrderRules.plain(l.getContractUnitPrice()));
            v.put("aboveContract", l.getContractUnitPrice() != null && l.getUnitPrice().compareTo(l.getContractUnitPrice()) > 0);
            v.put("discountAmount", OrderRules.plain(l.getDiscountAmount()));
            v.put("taxAmount", OrderRules.plain(l.getTaxAmount()));
            v.put("lineTotal", OrderRules.plain(l.getLineTotal()));
            v.put("overReceiptPct", OrderRules.plain(l.getOverReceiptPct()));
            v.put("underReceiptPct", OrderRules.plain(l.getUnderReceiptPct()));
            v.put("taxes", tax.getOrDefault(l.getId(), List.of()).stream().map(x -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("taxCode", x.getTaxCode());
                m.put("jurisdictionCode", x.getJurisdictionCode());
                m.put("rate", OrderRules.plain(x.getTaxRate()));
                m.put("taxableAmount", OrderRules.plain(x.getTaxableAmount()));
                m.put("taxAmount", OrderRules.plain(x.getTaxAmount()));
                return m;
            }).toList());
            v.put("schedules", sched.getOrDefault(l.getId(), List.of()).stream().map(this::schedule).toList());
            out.add(v);
        }
        return out;
    }

    public Map<String, Object> schedule(DeliverySchedule s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("scheduleNumber", s.getScheduleNumber());
        m.put("facilityCode", s.getDestinationFacilityRef());
        m.put("status", s.getStatus().name());
        m.put("scheduledQty", OrderRules.plain(s.getScheduledQty()));
        m.put("cancelledQty", OrderRules.plain(s.getCancelledQty()));
        m.put("receivedQty", OrderRules.plain(s.getReceivedQty()));
        m.put("openQty", OrderRules.plain(s.openQty()));
        m.put("requestedShipDate", s.getRequestedShipDate());
        m.put("requestedDeliveryDate", s.getRequestedDeliveryDate());
        m.put("confirmedDeliveryDate", s.getConfirmedDeliveryDate());
        return m;
    }

    /** What an event carries: the header and the lines with their deliveries (receiving plans from it). */
    public Map<String, Object> eventBody(PurchaseOrder po) {
        Map<String, Object> v = summary(po);
        v.remove("createdBy");
        v.remove("updatedBy");
        v.remove("buyer");
        v.remove("submittedBy");
        v.put("lines", lines(po));
        return v;
    }

    /** Everything about one order. */
    public Map<String, Object> detail(PurchaseOrder po) {
        String t = po.getTenantId();
        Long id = po.getId();
        Map<String, Object> v = summary(po);
        v.put("addresses", addresses.findByTenantIdAndPoIdOrderById(t, id).stream().map(a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", a.getAddressRole().name());
            m.put("code", a.getAddressCode());
            m.put("partyName", a.getPartyName());
            m.put("line1", a.getLine1());
            m.put("line2", a.getLine2());
            m.put("city", a.getCity());
            m.put("subdivision", a.getSubdivision());
            m.put("postalCode", a.getPostalCode());
            m.put("countryCode", a.getCountryCode());
            return m;
        }).toList());
        List<PurchaseOrderLine> lineList = lines.findByTenantIdAndPoIdOrderByLineNumber(t, id);
        Map<Long, Integer> lineNo = lineList.stream().collect(Collectors.toMap(PurchaseOrderLine::getId, PurchaseOrderLine::getLineNumber));
        v.put("lines", lines(po));
        v.put("charges", charges.findByTenantIdAndPoIdOrderById(t, id).stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("chargeCode", c.getChargeCode());
            m.put("chargeType", c.getChargeType().name());
            m.put("amount", OrderRules.plain(c.getAmount()));
            m.put("lineNumber", c.getPoLineId() == null ? null : lineNo.get(c.getPoLineId()));
            return m;
        }).toList());
        v.put("approvals", approvals.findByTenantIdAndPoIdOrderByRevisionNumberAscStageNumberAsc(t, id).stream().map(a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("revision", a.getRevisionNumber());
            m.put("stage", a.getStageNumber());
            m.put("approverRole", a.getStageNumber() == 1 ? "procurement-buyer or procurement-manager" : "procurement-manager");
            m.put("decision", a.getDecision().name());
            m.put("approver", a.getApproverSubject());
            m.put("decidedAt", a.getDecidedAt());
            m.put("comments", a.getComments());
            return m;
        }).toList());
        v.put("holds", holds.findByTenantIdAndPoIdOrderById(t, id).stream().map(this::hold).toList());
        v.put("revisions", revisions.findByTenantIdAndPoIdOrderByRevisionNumber(t, id).stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("revision", r.getRevisionNumber());
            m.put("reason", r.getRevisionReason());
            m.put("issuedBy", r.getChangedBySubject());
            m.put("issuedAt", r.getIssuedAt());
            m.put("sha256", java.util.HexFormat.of().formatHex(r.getSnapshotSha256()));
            return m;
        }).toList());
        Map<Long, List<PoAcknowledgmentLine>> ackLinesById = ackLines.findByTenantIdAndPoIdOrderById(t, id).stream()
                .collect(Collectors.groupingBy(PoAcknowledgmentLine::getAckId));
        v.put("acknowledgments", acks.findByTenantIdAndPoIdOrderById(t, id).stream().map(a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ackReference", a.getAckReference());
            m.put("status", a.getAckStatus().name());
            m.put("revision", a.getRevisionNumber());
            m.put("receivedAt", a.getReceivedAt());
            m.put("sourceSystem", a.getSourceSystem());
            m.put("recordedBy", a.getCreatedBy());
            m.put("lines", ackLinesById.getOrDefault(a.getId(), List.of()).stream().map(x -> {
                Map<String, Object> lm = new LinkedHashMap<>();
                lm.put("lineNumber", lineNo.get(x.getPoLineId()));
                lm.put("acceptedQty", OrderRules.plain(x.getAcceptedQty()));
                lm.put("rejectedQty", OrderRules.plain(x.getRejectedQty()));
                lm.put("proposedUnitPrice", OrderRules.plain(x.getProposedUnitPrice()));
                lm.put("proposedDeliveryDate", x.getProposedDeliveryDate());
                lm.put("reasonCode", x.getReasonCode());
                return lm;
            }).toList());
            return m;
        }).toList());
        v.put("cancellations", cancellations.findByTenantIdAndPoIdOrderById(t, id).stream().map(c -> cancellation(c, lineNo, po)).toList());
        Map<Long, PoReceiptEvent> receiptById = new HashMap<>();
        v.put("receipts", receipts.findByTenantIdAndPoIdOrderById(t, id).stream().map(r -> {
            receiptById.put(r.getId(), r);
            return receipt(r, lineNo);
        }).toList());
        v.put("discrepancies", discrepancies.findByTenantIdAndPoIdOrderById(t, id).stream().map(d -> discrepancy(d, lineNo, po)).toList());
        v.put("history", history.findByTenantIdAndPoIdOrderById(t, id).stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", h.getPreviousStatus());
            m.put("to", h.getNewStatus());
            m.put("at", h.getChangedAt());
            m.put("by", h.getActorSubject());
            m.put("reason", h.getReasonCode());
            return m;
        }).toList());
        return v;
    }

    public Map<String, Object> hold(PoHold h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", h.getId());
        m.put("holdType", h.getHoldType());
        m.put("reasonCode", h.getReasonCode());
        m.put("active", h.active());
        m.put("placedAt", h.getPlacedAt());
        m.put("placedBy", h.getCreatedBy());
        m.put("releasedAt", h.getReleasedAt());
        m.put("releasedBy", h.getReleasedBy());
        return m;
    }

    public Map<String, Object> cancellation(PoCancellation c, Map<Long, Integer> lineNo, PurchaseOrder po) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestNumber", c.getRequestNumber());
        m.put("poNumber", po == null ? null : po.getPoNumber());
        m.put("lineNumber", lineNo.get(c.getPoLineId()));
        m.put("status", c.getStatus().name());
        m.put("requestedQty", OrderRules.plain(c.getRequestedQty()));
        m.put("approvedQty", OrderRules.plain(c.getApprovedQty()));
        m.put("reasonCode", c.getReasonCode());
        m.put("requestedAt", c.getRequestedAt());
        m.put("requestedBy", c.getCreatedBy());
        m.put("decidedBy", c.getStatus() == PoCancellation.Status.REQUESTED ? null : c.getUpdatedBy());
        m.put("appliedAt", c.getAppliedAt());
        return m;
    }

    public Map<String, Object> receipt(PoReceiptEvent r, Map<Long, Integer> lineNo) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("receiptId", uuid(r.getSourceEventId()));
        m.put("receiptLineRef", r.getReceiptLineRef());
        m.put("lineNumber", lineNo.get(r.getPoLineId()));
        m.put("movementType", r.getMovementType().name());
        m.put("quantity", OrderRules.plain(r.getQuantity()));
        m.put("uomCode", r.getUomCode());
        m.put("occurredAt", r.getOccurredAt());
        m.put("recordedBy", r.getCreatedBy());
        return m;
    }

    public Map<String, Object> discrepancy(PoReceiptDiscrepancy d, Map<Long, Integer> lineNo, PurchaseOrder po) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("poNumber", po == null ? null : po.getPoNumber());
        m.put("lineNumber", lineNo.get(d.getPoLineId()));
        m.put("type", d.getDiscrepancyType().name());
        m.put("quantity", OrderRules.plain(d.getQuantity()));
        m.put("resolution", d.getResolutionStatus().name());
        m.put("note", d.getResolutionNote());
        m.put("openedAt", d.getCreatedAt());
        m.put("updatedBy", d.getUpdatedBy());
        return m;
    }

    /** Line ids to line numbers of an order. */
    public Map<Long, Integer> lineNumbers(String tenantId, Long poId) {
        return lines.findByTenantIdAndPoIdOrderByLineNumber(tenantId, poId).stream()
                .collect(Collectors.toMap(PurchaseOrderLine::getId, PurchaseOrderLine::getLineNumber));
    }

    public static String uuid(byte[] b) {
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(b);
        return new UUID(bb.getLong(), bb.getLong()).toString();
    }

    public static byte[] bytes(UUID u) {
        return java.nio.ByteBuffer.allocate(16).putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits()).array();
    }
}
