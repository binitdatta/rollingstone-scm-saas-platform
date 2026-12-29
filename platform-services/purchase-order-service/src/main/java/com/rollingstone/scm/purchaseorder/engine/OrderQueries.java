package com.rollingstone.scm.purchaseorder.engine;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.purchaseorder.common.error.ApiException;
import com.rollingstone.scm.purchaseorder.common.json.JsonSupport;
import com.rollingstone.scm.purchaseorder.common.security.Actor;
import com.rollingstone.scm.purchaseorder.common.security.CurrentActor;
import com.rollingstone.scm.purchaseorder.common.security.Permission;
import com.rollingstone.scm.purchaseorder.common.web.PageResponse;
import com.rollingstone.scm.purchaseorder.common.web.Paging;
import com.rollingstone.scm.purchaseorder.order.DeliverySchedule;
import com.rollingstone.scm.purchaseorder.order.PoApproval;
import com.rollingstone.scm.purchaseorder.order.PoCancellation;
import com.rollingstone.scm.purchaseorder.order.PoHold;
import com.rollingstone.scm.purchaseorder.order.PoReceiptDiscrepancy;
import com.rollingstone.scm.purchaseorder.order.PoRevision;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder.Status;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrderLine;
import com.rollingstone.scm.purchaseorder.tenant.TenantContext;

/**
 * Read models: order lists and detail, the revisions sent to suppliers, what waits for my approval, what receiving
 * should expect (open deliveries by facility and date), cancellation requests, discrepancies and the dashboard.
 */
@Service
@Transactional(readOnly = true)
public class OrderQueries {

    private final TenantContext tenants;
    private final CurrentActor currentActor;
    private final OrderViews views;
    private final JsonSupport json;
    private final Clock clock;
    private final PurchaseOrder.Repository orders;
    private final PurchaseOrderLine.Repository lines;
    private final DeliverySchedule.Repository schedules;
    private final PoApproval.Repository approvals;
    private final PoRevision.Repository revisions;
    private final PoCancellation.Repository cancellations;
    private final PoReceiptDiscrepancy.Repository discrepancies;
    private final PoHold.Repository holds;

    public OrderQueries(TenantContext tenants, CurrentActor currentActor, OrderViews views, JsonSupport json, Clock clock,
                        PurchaseOrder.Repository orders, PurchaseOrderLine.Repository lines, DeliverySchedule.Repository schedules,
                        PoApproval.Repository approvals, PoRevision.Repository revisions, PoCancellation.Repository cancellations,
                        PoReceiptDiscrepancy.Repository discrepancies, PoHold.Repository holds) {
        this.tenants = tenants;
        this.currentActor = currentActor;
        this.views = views;
        this.json = json;
        this.clock = clock;
        this.orders = orders;
        this.lines = lines;
        this.schedules = schedules;
        this.approvals = approvals;
        this.revisions = revisions;
        this.cancellations = cancellations;
        this.discrepancies = discrepancies;
        this.holds = holds;
    }

    /** With {@code item}, each order also carries that item's deliveries, and the answer its totals per status and facility. */
    public OrderSearch list(String tenant, String status, String supplier, String buyer, String item, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        Status s = status == null || status.isBlank() ? null : OrderRules.parse(Status.class, status, "status");
        String sup = blankToNull(supplier, true);
        String i = blankToNull(item, true);
        Page<PurchaseOrder> p = orders.search(t, s, sup, like(buyer), i, like(q), Paging.of(page, size, Sort.unsorted()));
        if (i == null || p.isEmpty()) {
            return OrderSearch.of(PageResponse.of(p, views::summary), i, List.of());
        }
        EnumSet<DeliverySchedule.Status> open = EnumSet.of(DeliverySchedule.Status.OPEN, DeliverySchedule.Status.PARTIAL);
        Map<Long, List<Map<String, Object>>> deliveries = new HashMap<>();
        for (DeliverySchedule.ItemDelivery d : schedules.itemDeliveries(t, p.map(PurchaseOrder::getId).getContent(), i, OrderRules.UNDELIVERED, open)) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("lineNumber", d.lineNumber());
            v.put("itemCode", i);
            v.put("facilityCode", d.facilityCode());
            v.put("dueDate", d.dueDate());
            v.put("orderedQty", OrderRules.plain(d.orderedQty()));
            v.put("openQty", OrderRules.plain(d.openQty()));
            v.put("uomCode", d.uomCode());
            v.put("openBaseQty", OrderRules.plain(d.openQty().multiply(d.baseUnitsPerUom())));
            deliveries.computeIfAbsent(d.poId(), k -> new ArrayList<>()).add(v);
        }
        PageResponse<Map<String, Object>> rows = PageResponse.of(p, po -> {
            Map<String, Object> v = views.summary(po);
            v.put("itemDeliveries", deliveries.getOrDefault(po.getId(), List.of()));
            return v;
        });
        return OrderSearch.of(rows, i, schedules.itemSums(t, i, s, sup, like(buyer), like(q), OrderRules.UNDELIVERED, open));
    }

    public Map<String, Object> get(String tenant, String number) {
        return views.detail(find(tenants.read(tenant).tenantId(), number));
    }

    public Map<String, Object> byId(String tenant, long id) {
        String t = tenants.read(tenant).tenantId();
        return views.detail(orders.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Purchase order", id)));
    }

    /** What the supplier received at revision {@code revision}: the stored snapshot and its hash. */
    public Map<String, Object> revision(String tenant, String number, int revision) {
        String t = tenants.read(tenant).tenantId();
        PurchaseOrder po = find(t, number);
        PoRevision r = revisions.findByTenantIdAndPoIdAndRevisionNumber(t, po.getId(), revision)
                .orElseThrow(() -> new ApiException.NotFound("Revision", po.getPoNumber() + " rev " + revision));
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("poNumber", po.getPoNumber());
        v.put("revision", r.getRevisionNumber());
        v.put("reason", r.getRevisionReason());
        v.put("issuedBy", r.getChangedBySubject());
        v.put("issuedAt", r.getIssuedAt());
        v.put("sha256Of", "the snapshot as canonical JSON (keys sorted, compact)");
        v.put("sha256", java.util.HexFormat.of().formatHex(r.getSnapshotSha256()));
        v.put("sha256Verified", java.util.Arrays.equals(JsonSupport.sha256(json.canonical(r.getSnapshotJson())), r.getSnapshotSha256()));
        v.put("order", json.read(r.getSnapshotJson()));
        return v;
    }

    /** Orders whose next approval stage the caller may decide (not bought or submitted by them; stage 2 for managers). */
    public List<Map<String, Object>> awaitingMyApproval(String tenant) {
        String t = tenants.read(tenant).tenantId();
        Actor a = currentActor.get();
        List<Map<String, Object>> out = new ArrayList<>();
        if (a.tenantId() == null || !Permission.APPROVE.allows(a)) {
            return out;
        }
        for (PurchaseOrder po : orders.findByTenantIdAndStatusIn(t, List.of(Status.PENDING_APPROVAL))) {
            if (a.wrote(po.getBuyerSubject()) || a.wrote(po.getSubmittedBy())) {
                continue;
            }
            List<PoApproval> stages = approvals.findByTenantIdAndPoIdAndRevisionNumberOrderByStageNumber(t, po.getId(), po.getRevisionNumber());
            PoApproval next = stages.stream().filter(x -> x.getDecision() == PoApproval.Decision.PENDING).findFirst().orElse(null);
            if (next == null) {
                continue;
            }
            if (next.getStageNumber() > 1 && (!Permission.APPROVE_HIGH_VALUE.allows(a)
                    || stages.stream().anyMatch(x -> x.getStageNumber() < next.getStageNumber() && a.wrote(x.getApproverSubject())))) {
                continue;
            }
            Map<String, Object> v = views.summary(po);
            v.put("stage", next.getStageNumber());
            v.put("stages", stages.size());
            out.add(v);
        }
        return out;
    }

    /**
     * Open deliveries of issued orders, by facility, item and date: what receiving should expect (overdue first). The totals
     * cover every matching delivery of the items on the page, so nobody (person or AI agent) has to add up rows.
     */
    public ExpectedReceipts expected(String tenant, String facility, String item, LocalDate from, LocalDate to, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        LocalDate today = LocalDate.now(clock);
        EnumSet<DeliverySchedule.Status> open = EnumSet.of(DeliverySchedule.Status.OPEN, DeliverySchedule.Status.PARTIAL);
        String f = blankToNull(facility, true);
        Page<DeliverySchedule> p = schedules.expected(t, OrderRules.WITH_SUPPLIER, open, f, blankToNull(item, true), from, to,
                Paging.of(page, size, Sort.unsorted()));
        Map<Long, PurchaseOrder> po = new HashMap<>();
        Map<Long, PurchaseOrderLine> line = new HashMap<>();
        PageResponse<Map<String, Object>> rows = PageResponse.of(p, s -> {
            PurchaseOrder o = po.computeIfAbsent(s.getPoId(), id -> orders.findById(id).orElseThrow());
            PurchaseOrderLine l = line.computeIfAbsent(s.getPoLineId(), id -> lines.findById(id).orElseThrow());
            LocalDate due = s.getConfirmedDeliveryDate() != null ? s.getConfirmedDeliveryDate() : s.getRequestedDeliveryDate();
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("poNumber", o.getPoNumber());
            v.put("poStatus", o.getStatus().name());
            v.put("supplierCode", o.getSupplierRef());
            v.put("lineNumber", l.getLineNumber());
            v.put("itemCode", l.getItemRef());
            v.put("supplierSku", l.getSupplierItemRef());
            v.put("description", l.getItemDescription());
            v.put("scheduleNumber", s.getScheduleNumber());
            v.put("facilityCode", s.getDestinationFacilityRef());
            v.put("dueDate", due);
            v.put("confirmed", s.getConfirmedDeliveryDate() != null);
            v.put("overdue", due.isBefore(today));
            v.put("openQty", OrderRules.plain(s.openQty()));
            v.put("uomCode", l.getUomCode());
            v.put("baseUnitsPerUom", OrderRules.plain(l.getBaseUnitsPerUom()));
            v.put("openBaseQty", OrderRules.plain(s.openQty().multiply(l.getBaseUnitsPerUom())));
            v.put("overReceiptPct", OrderRules.plain(l.getOverReceiptPct()));
            return v;
        });
        List<String> items = line.values().stream().map(PurchaseOrderLine::getItemRef).distinct().toList();
        return ExpectedReceipts.of(rows, items.isEmpty() ? List.of()
                : schedules.expectedTotals(t, OrderRules.WITH_SUPPLIER, open, items, f, from, to));
    }

    public PageResponse<Map<String, Object>> cancellations(String tenant, String status, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        PoCancellation.Status s = status == null || status.isBlank() ? null : OrderRules.parse(PoCancellation.Status.class, status, "status");
        Map<Long, PurchaseOrder> po = new HashMap<>();
        return PageResponse.of(cancellations.search(t, s, Paging.of(page, size, Sort.unsorted())), c -> {
            PurchaseOrder o = po.computeIfAbsent(c.getPoId(), id -> orders.findById(id).orElseThrow());
            return views.cancellation(c, views.lineNumbers(t, o.getId()), o);
        });
    }

    public Map<String, Object> cancellation(String tenant, String requestNumber) {
        String t = tenants.read(tenant).tenantId();
        PoCancellation c = cancellations.findByTenantIdAndRequestNumber(t, requestNumber.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Cancellation request", requestNumber));
        PurchaseOrder o = orders.findById(c.getPoId()).orElseThrow();
        return views.cancellation(c, views.lineNumbers(t, o.getId()), o);
    }

    public PageResponse<Map<String, Object>> discrepancies(String tenant, String status, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        PoReceiptDiscrepancy.Resolution s = status == null || status.isBlank() ? null
                : OrderRules.parse(PoReceiptDiscrepancy.Resolution.class, status, "status");
        Map<Long, PurchaseOrder> po = new HashMap<>();
        return PageResponse.of(discrepancies.search(t, s, Paging.of(page, size, Sort.unsorted())), d -> {
            PurchaseOrder o = po.computeIfAbsent(d.getPoId(), id -> orders.findById(id).orElseThrow());
            return views.discrepancy(d, views.lineNumbers(t, o.getId()), o);
        });
    }

    public Map<String, Object> discrepancy(String tenant, long id) {
        String t = tenants.read(tenant).tenantId();
        PoReceiptDiscrepancy d = discrepancies.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Discrepancy", id));
        PurchaseOrder o = orders.findById(d.getPoId()).orElseThrow();
        return views.discrepancy(d, views.lineNumbers(t, o.getId()), o);
    }

    /** Orders by status, value waiting for approval and still open (per currency), and open work. */
    public Map<String, Object> dashboard(String tenant) {
        TenantContext.Scope scope = tenants.read(tenant);
        String t = scope.tenantId();
        Map<String, Object> v = new LinkedHashMap<>();
        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (Status s : Status.values()) {
            byStatus.put(s.name(), orders.countByTenantIdAndStatus(t, s));
        }
        v.put("ordersByStatus", byStatus);
        Map<String, BigDecimal> pending = new TreeMap<>();
        Map<String, BigDecimal> open = new TreeMap<>();
        for (PurchaseOrder po : orders.findByTenantIdAndStatusIn(t, List.of(Status.PENDING_APPROVAL, Status.APPROVED, Status.ISSUED,
                Status.ACKNOWLEDGED, Status.PARTIALLY_RECEIVED))) {
            Map<String, BigDecimal> target = po.getStatus() == Status.PENDING_APPROVAL ? pending : open;
            target.merge(po.getCurrencyCode(), po.getGrandTotal(), BigDecimal::add);
        }
        pending.replaceAll((k, x) -> OrderRules.plain(x));
        open.replaceAll((k, x) -> OrderRules.plain(x));
        v.put("valuePendingApproval", pending);
        v.put("valueOpen", open);
        v.put("awaitingMyApproval", scope.template() ? 0 : awaitingMyApproval(tenant).size());
        long overdue = schedules.expected(t, OrderRules.WITH_SUPPLIER, EnumSet.of(DeliverySchedule.Status.OPEN, DeliverySchedule.Status.PARTIAL),
                null, null, null, LocalDate.now(clock).minusDays(1), Paging.of(0, 1, Sort.unsorted())).getTotalElements();
        v.put("overdueDeliveries", overdue);
        v.put("openDiscrepancies", discrepancies.countByTenantIdAndResolutionStatusIn(t,
                List.of(PoReceiptDiscrepancy.Resolution.OPEN, PoReceiptDiscrepancy.Resolution.INVESTIGATING)));
        v.put("activeHolds", holds.countByTenantIdAndReleasedAtIsNull(t));
        v.put("pendingCancellations", cancellations.countByTenantIdAndStatus(t, PoCancellation.Status.REQUESTED));
        return v;
    }

    private PurchaseOrder find(String tenantId, String number) {
        return orders.findByTenantIdAndPoNumber(tenantId, number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Purchase order", number));
    }

    private static String like(String s) {
        return s == null || s.isBlank() ? null : "%" + s.trim().toLowerCase(Locale.ROOT) + "%";
    }

    private static String blankToNull(String s, boolean upper) {
        return s == null || s.isBlank() ? null : upper ? s.trim().toUpperCase(Locale.ROOT) : s.trim();
    }
}
