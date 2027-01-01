package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.common.web.PageResponse;
import com.rollingstone.scm.ordermanagement.common.web.Paging;
import com.rollingstone.scm.ordermanagement.engine.OrderJournal;
import com.rollingstone.scm.ordermanagement.order.NetworkReservation;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderLineSerial;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices;
import com.rollingstone.scm.ordermanagement.tenant.TenantContext;

/** Every read of returns: the work lists, one return with all its steps, what of an order can still come back. */
@Service
@Transactional(readOnly = true)
public class ReturnQueries {

    /** What people open the list for. */
    public static final List<String> WORK = List.of("APPROVE", "RECEIVE", "GRADE", "REFUND", "FAILED");

    private final TenantContext tenants;
    private final RemoteServices remote;
    private final NetworkReservation.Repository reservations;
    private final ReturnService service;
    private final OrderHeader.Repository orders;
    private final ReturnPolicy.Repository policies;
    private final ReturnAuthorization.Repository returns;
    private final ReturnLine.Repository lines;
    private final ReturnEligibility.Repository eligibility;
    private final ReturnApproval.Repository approvals;
    private final ReturnTransport.Repository transports;
    private final ReturnReceipt.Repository receipts;
    private final ReturnReceiptLine.Repository receiptLines;
    private final ReturnSerial.Repository serials;
    private final OrderLineSerial.Repository shippedUnits;
    private final ReturnInspection.Repository inspections;
    private final ReturnDisposition.Repository dispositions;
    private final ReturnCommand.Repository commands;
    private final RefundRequest.Repository refunds;
    private final RefundLine.Repository refundLines;
    private final RefundResult.Repository refundResults;
    private final ReturnStatusHistory.Repository history;

    public ReturnQueries(TenantContext tenants, RemoteServices remote, NetworkReservation.Repository reservations, ReturnService service, OrderHeader.Repository orders, ReturnPolicy.Repository policies,
                         ReturnAuthorization.Repository returns, ReturnLine.Repository lines, ReturnEligibility.Repository eligibility,
                         ReturnApproval.Repository approvals, ReturnTransport.Repository transports, ReturnReceipt.Repository receipts,
                         ReturnReceiptLine.Repository receiptLines, ReturnSerial.Repository serials, ReturnInspection.Repository inspections,
                         ReturnDisposition.Repository dispositions, ReturnCommand.Repository commands, RefundRequest.Repository refunds,
                         RefundLine.Repository refundLines, RefundResult.Repository refundResults, ReturnStatusHistory.Repository history,
                         OrderLineSerial.Repository shippedUnits) {
        this.tenants = tenants;
        this.remote = remote;
        this.reservations = reservations;
        this.service = service;
        this.orders = orders;
        this.policies = policies;
        this.returns = returns;
        this.lines = lines;
        this.eligibility = eligibility;
        this.approvals = approvals;
        this.transports = transports;
        this.receipts = receipts;
        this.receiptLines = receiptLines;
        this.serials = serials;
        this.shippedUnits = shippedUnits;
        this.inspections = inspections;
        this.dispositions = dispositions;
        this.commands = commands;
        this.refunds = refunds;
        this.refundLines = refundLines;
        this.refundResults = refundResults;
        this.history = history;
    }

    public PageResponse<Map<String, Object>> list(String tenant, String status, String facility, String work, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        ReturnAuthorization.Status s = null;
        if (status != null && !status.isBlank()) {
            try {
                s = ReturnAuthorization.Status.valueOf(status.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new ApiException.BadRequest("INVALID_FILTER", "status must be one of " + List.of(ReturnAuthorization.Status.values()));
            }
        }
        String w = upper(work);
        if (w != null && !WORK.contains(w)) {
            throw new ApiException.BadRequest("INVALID_FILTER", "work must be one of " + WORK);
        }
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return PageResponse.of(returns.search(t, s, upper(facility), like, w, Paging.of(page, size, Sort.by(Sort.Direction.DESC, "id"))), this::summary);
    }

    public Map<String, Object> get(String tenant, String rma) {
        String t = tenants.read(tenant).tenantId();
        return detail(returns.findByTenantIdAndRmaNumber(t, rma).orElseThrow(() -> new ApiException.NotFound("Return", rma)));
    }

    public Map<String, Object> byId(long id) {
        return detail(returns.findById(id).orElseThrow());
    }

    /** The returns of an order, newest last (for the order page). */
    public List<Map<String, Object>> ofOrder(String tenant, String orderNumber) {
        String t = tenants.read(tenant).tenantId();
        return orders.findByTenantIdAndOrderNumber(t, orderNumber).map(o -> returns.findByTenantIdAndOrderIdOrderById(t, o.getId()).stream()
                .map(this::summary).toList()).orElse(List.of());
    }

    public Map<String, Object> returnable(String tenant, String orderNumber) {
        String t = tenants.read(tenant).tenantId();
        OrderHeader o = orders.findByTenantIdAndOrderNumber(t, orderNumber).orElseThrow(() -> new ApiException.NotFound("Order", orderNumber));
        ReturnPolicy p = service.policyFor(o);
        RemoteServices.ReturnTerms agreed = remote.returnTerms(t, o.getCustomerRef());
        int days = p == null ? 0 : ReturnService.days(p, agreed);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("orderNumber", o.getOrderNumber());
        v.put("customerAccountNumber", o.getCustomerRef());
        v.put("currencyCode", o.getCurrencyCode());
        v.put("policy", p == null ? null : policy(p.getCode(), p.getName(), agreed.code(), days, p.getRestockingFeePct(), p.getAutoApproveLimit(), p.getLimitCurrency()));
        List<Map<String, Object>> ls = new ArrayList<>();
        for (ReturnService.Returnable r : service.returnable(o)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("orderLineNumber", r.line().getLineNumber());
            m.put("itemCode", r.line().getItemRef());
            m.put("uomCode", r.line().getBaseUomCode());
            m.put("orderUomCode", r.line().getUomCode());
            m.put("shipped", num(r.shipped()));
            m.put("returned", num(r.returned()));
            m.put("returnable", num(r.open()));
            m.put("shippedAt", r.shippedAt());
            m.put("deliveredOn", r.deliveredOn());
            m.put("facilityCode", r.facility());
            m.put("returnUntil", r.countsFrom() == null || p == null ? null : r.countsFrom().plus(java.time.Duration.ofDays(days)));
            ls.add(m);
        }
        v.put("lines", ls);
        v.put("anyReturnable", ls.stream().anyMatch(m -> ((BigDecimal) m.get("returnable")).signum() > 0));
        return v;
    }

    /** Where returned goods were put down last at the facility: offered as the place for the next ones. */
    public String usualLocation(String tenant, String facility) {
        List<String> l = receiptLines.lastLocations(tenants.read(tenant).tenantId(), facility, PageRequest.of(0, 1));
        return l.isEmpty() ? null : l.getFirst();
    }

    public Map<String, Object> dashboard(String tenant) {
        String t = tenants.read(tenant).tenantId();
        Map<String, Object> v = new LinkedHashMap<>();
        for (ReturnAuthorization.Status s : ReturnAuthorization.Status.values()) {
            v.put(s.name(), returns.countByTenantIdAndStatus(t, s));
        }
        v.put("toGrade", receiptLines.countByTenantIdAndStatus(t, ReturnReceiptLine.Status.IN_STOCK));
        v.put("refundsToDecide", refunds.countByTenantIdAndStatus(t, RefundRequest.Status.PROPOSED));
        v.put("failed", commands.countByTenantIdAndStatus(t, ReturnCommand.Status.FAILED));
        return v;
    }

    // ------------------------------------------------------------------ views

    private Map<String, Object> summary(ReturnAuthorization a) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", a.getId());
        v.put("rmaNumber", a.getRmaNumber());
        v.put("status", a.getStatus().name());
        v.put("orderNumber", a.getOrderNumber());
        v.put("customerAccountNumber", a.getCustomerRef());
        v.put("facilityCode", a.getFacilityRef());
        v.put("value", num(a.getValueAmount()));
        v.put("currencyCode", a.getCurrencyCode());
        v.put("requestedAt", a.getRequestedAt());
        v.put("requestedBy", a.getCreatedBy());
        v.put("closedAt", a.getClosedAt());
        v.put("version", a.version());
        return v;
    }

    private static Map<String, Object> policy(String code, String name, String customerPolicy, Integer days, BigDecimal fee, BigDecimal limit, String currency) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("name", name);
        m.put("customerPolicyCode", customerPolicy); // agreed with this customer: its days win
        m.put("returnDays", days);
        m.put("restockingFeePct", num(fee));
        if (limit != null) {
            m.put("autoApproveLimit", num(limit));
            m.put("limitCurrency", currency);
        }
        return m;
    }

    /**
     * The lots that left for each line of a return ({line number: lots}), for the dock to compare with the label. Read
     * from the order's reservations in inventory; lines without lots, or an inventory that does not answer, are left out.
     */
    public Map<Integer, List<String>> shippedLots(String tenant, String rma) {
        String t = tenants.read(tenant).tenantId();
        ReturnAuthorization a = returns.findByTenantIdAndRmaNumber(t, rma).orElseThrow(() -> new ApiException.NotFound("Return", rma));
        Map<Integer, List<String>> out = new LinkedHashMap<>();
        for (ReturnLine l : lines.findByTenantIdAndAuthorizationIdOrderByLineNumber(t, a.getId())) {
            java.util.Set<String> lots = new java.util.TreeSet<>();
            for (NetworkReservation n : reservations.findByTenantIdAndOrderLineIdOrderById(t, l.getOrderLineId())) {
                try {
                    lots.addAll(remote.issuedLots(t, n.getReservationKey()));
                } catch (ApiException e) {
                    return out; // only a help for the dock: without it the label still says the lot
                }
            }
            if (!lots.isEmpty()) {
                out.put(l.getLineNumber(), List.copyOf(lots));
            }
        }
        return out;
    }

    private Map<String, Object> detail(ReturnAuthorization a) {
        String t = a.getTenantId();
        Map<String, Object> v = summary(a);
        v.put("legalEntityCode", a.getOwnerRef());
        v.put("comment", a.getComment());
        ReturnPolicy p = policies.findByTenantIdAndId(t, a.getPolicyId()).orElseThrow();
        v.put("policy", policy(p.getCode(), p.getName(), a.getCustomerPolicyCode(), a.getReturnDays(), a.getRestockingFeePct(), null, null)); // the terms it was requested under
        transports.findByTenantIdAndAuthorizationId(t, a.getId()).ifPresent(x -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("carrierCode", x.getCarrierRef());
            m.put("trackingNumber", x.getTrackingNumber());
            m.put("status", x.getStatus());
            v.put("transport", m);
        });

        List<ReturnLine> ls = lines.findByTenantIdAndAuthorizationIdOrderByLineNumber(t, a.getId());
        Map<Long, ReturnLine> lineById = new HashMap<>();
        ls.forEach(l -> lineById.put(l.getId(), l));
        Map<Long, ReturnEligibility> judged = new HashMap<>();
        eligibility.findByTenantIdAndLineIdInOrderById(t, lineById.keySet()).forEach(e -> judged.put(e.getLineId(), e));
        List<Map<String, Object>> lv = new ArrayList<>();
        for (ReturnLine l : ls) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", l.getLineNumber());
            m.put("orderLineNumber", l.getOrderLineNumber());
            m.put("itemCode", l.getItemRef());
            m.put("shippedSerialNumbers", shippedUnits.findByTenantIdAndOrderLineIdInOrderById(t, List.of(l.getOrderLineId())).stream().map(OrderLineSerial::getSerialNumber).toList());
            m.put("uomCode", l.getUom());
            m.put("requested", num(l.getRequestedQty()));
            m.put("authorized", num(l.getAuthorizedQty()));
            m.put("received", num(l.getReceivedQty()));
            m.put("graded", num(l.getGradedQty()));
            m.put("expected", num(l.getAuthorizedQty().subtract(l.getReceivedQty())));
            m.put("reasonCode", l.getReasonCode());
            m.put("sellerFault", ReturnRequests.REASONS.getOrDefault(l.getReasonCode(), false));
            m.put("comment", l.getComment());
            ReturnEligibility e = judged.get(l.getId());
            m.put("eligibility", e == null ? null : e.getResult());
            m.put("eligibilityReason", e == null ? null : e.getReasonCode());
            m.put("eligibilityDetail", e == null ? null : e.getDetail());
            lv.add(m);
        }
        v.put("lines", lv);
        v.put("decisions", approvals.findByTenantIdAndAuthorizationIdOrderById(t, a.getId()).stream().map(x -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("decision", x.getDecision());
            m.put("by", x.getApprover());
            m.put("at", x.getDecidedAt());
            m.put("comment", x.getComment());
            return m;
        }).toList());

        // arrivals, with what was decided about them
        List<ReturnReceipt> rs = receipts.findByTenantIdAndAuthorizationIdOrderById(t, a.getId());
        Map<Long, String> receiptNumber = new HashMap<>();
        List<Map<String, Object>> rv = new ArrayList<>();
        boolean toGrade = false;
        List<Long> arrivalIds = new ArrayList<>();
        Map<Long, List<Map<String, Object>>> decided = new HashMap<>();
        for (ReturnReceipt r : rs) {
            receiptNumber.put(r.getId(), r.getReceiptNumber());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("receiptNumber", r.getReceiptNumber());
            m.put("status", r.getStatus().name());
            m.put("facilityCode", r.getFacilityRef());
            m.put("receivedAt", r.getReceivedAt());
            m.put("receivedBy", r.getCreatedBy());
            List<Map<String, Object>> av = new ArrayList<>();
            for (ReturnReceiptLine x : receiptLines.findByTenantIdAndReceiptIdOrderById(t, r.getId())) {
                ReturnLine l = lineById.get(x.getLineId());
                Map<String, Object> n = new LinkedHashMap<>();
                n.put("receiptLineId", x.getId());
                n.put("lineNumber", l.getLineNumber());
                n.put("itemCode", l.getItemRef());
                n.put("uomCode", l.getUom());
                n.put("quantity", num(x.getReceivedQty()));
                n.put("graded", num(x.getGradedQty()));
                n.put("toGrade", num(x.getReceivedQty().subtract(x.getGradedQty())));
                n.put("locationCode", x.getLocationRef());
                n.put("lotCode", x.getLotRef());
                n.put("status", x.getStatus().name());
                n.put("inventoryBalanceId", x.getBalanceRef());
                List<ReturnSerial> sn = serials.findByTenantIdAndReceiptLineIdOrderById(t, x.getId());
                n.put("serialNumbers", sn.stream().map(ReturnSerial::getSerialNumber).toList());
                n.put("serialNumbersToGrade", sn.stream().filter(s -> s.getDispositionId() == null).map(ReturnSerial::getSerialNumber).toList());
                List<Map<String, Object>> dv = new ArrayList<>();
                decided.put(x.getId(), dv);
                n.put("dispositions", dv);
                av.add(n);
                arrivalIds.add(x.getId());
                toGrade |= x.getStatus() == ReturnReceiptLine.Status.IN_STOCK;
            }
            m.put("lines", av);
            rv.add(m);
        }
        v.put("receipts", rv);
        if (!arrivalIds.isEmpty()) {
            Map<Long, ReturnInspection> looked = new HashMap<>();
            inspections.findByTenantIdAndReceiptLineIdInOrderById(t, arrivalIds).forEach(i -> looked.put(i.getId(), i));
            for (ReturnDisposition d : dispositions.findByTenantIdAndReceiptLineIdInOrderById(t, arrivalIds)) {
                ReturnInspection i = looked.get(d.getInspectionId());
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("dispositionId", d.getId());
                m.put("grade", i.getGrade());
                m.put("disposition", d.getDispositionType().name());
                m.put("quantity", num(d.getQuantity()));
                m.put("status", d.getStatus().name());
                m.put("disposalMethod", d.getDisposalMethod());
                m.put("evidence", d.getEvidenceRef());
                m.put("serialNumbers", serials.findByTenantIdAndDispositionIdOrderById(t, d.getId()).stream().map(ReturnSerial::getSerialNumber).toList());
                m.put("comment", i.getComment());
                m.put("by", i.getInspector());
                m.put("at", i.getInspectedAt());
                decided.get(d.getReceiptLineId()).add(m);
            }
        }

        List<Map<String, Object>> fv = new ArrayList<>();
        BigDecimal paid = BigDecimal.ZERO;
        for (RefundRequest f : refunds.findByTenantIdAndAuthorizationIdOrderById(t, a.getId())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("refundNumber", f.getRefundNumber());
            m.put("receiptNumber", receiptNumber.get(f.getReceiptId()));
            m.put("status", f.getStatus().name());
            m.put("currencyCode", f.getCurrency());
            m.put("calculated", num(f.getCalculatedAmount()));
            m.put("amount", num(f.getAmount()));
            m.put("paymentReference", f.getPaymentRef());
            m.put("decidedBy", f.getDecidedBy());
            m.put("decidedAt", f.getDecidedAt());
            m.put("comment", f.getComment());
            m.put("paymentResults", refundResults.findByTenantIdAndRefundIdOrderById(t, f.getId()).stream().map(RefundResult::getResult).toList());
            m.put("lines", refundLines.findByTenantIdAndRefundIdOrderById(t, f.getId()).stream().map(x -> {
                Map<String, Object> n = new LinkedHashMap<>();
                n.put("lineNumber", lineById.get(x.getLineId()).getLineNumber());
                n.put("itemCode", lineById.get(x.getLineId()).getItemRef());
                n.put("quantity", num(x.getQuantity()));
                n.put("goods", num(x.getAmount()));
                n.put("tax", num(x.getTaxAmount()));
                n.put("freight", num(x.getFreightAmount()));
                n.put("fee", num(x.getFeeAmount()));
                return n;
            }).toList());
            fv.add(m);
            paid = f.getStatus() == RefundRequest.Status.PAID ? paid.add(f.getAmount()) : paid;
        }
        v.put("refunds", fv);
        v.put("refunded", num(paid));

        List<ReturnCommand> cs = commands.findByTenantIdAndAuthorizationIdOrderById(t, a.getId());
        v.put("inventoryCommands", cs.stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("commandId", OrderJournal.uuid(c.getCommandUuid()).toString());
            m.put("operation", c.getOperation().name());
            m.put("receiptLineId", c.getReceiptLineId());
            m.put("quantity", num(c.getQuantity()));
            m.put("status", c.getStatus().name());
            m.put("transactionNumber", c.getResultRef());
            m.put("attempts", c.getAttempts());
            m.put("lastError", c.getLastError());
            m.put("onBehalfOf", c.getOnBehalfOf());
            m.put("submittedAt", c.getSubmittedAt());
            return m;
        }).toList());
        v.put("history", history.findByTenantIdAndAuthorizationIdOrderById(t, a.getId()).stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", h.getFromStatus());
            m.put("to", h.getToStatus());
            m.put("reason", h.getReasonCode());
            m.put("comment", h.getComment());
            m.put("at", h.getOccurredAt());
            m.put("by", h.getCreatedBy());
            return m;
        }).toList());
        v.put("toGrade", toGrade);
        v.put("restocked", decided.values().stream().flatMap(List::stream).anyMatch(d -> "RESTOCK".equals(d.get("disposition")) && "DONE".equals(d.get("status"))));
        v.put("failed", cs.stream().anyMatch(c -> c.getStatus() == ReturnCommand.Status.FAILED));
        v.put("waitingForInventory", cs.stream().anyMatch(c -> c.getStatus() == ReturnCommand.Status.PENDING));
        v.put("refundToDecide", fv.stream().anyMatch(f -> Objects.equals(f.get("status"), "PROPOSED")));
        return v;
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    /** 12.000000 -> 12, never 1E+2. */
    static BigDecimal num(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }
}
