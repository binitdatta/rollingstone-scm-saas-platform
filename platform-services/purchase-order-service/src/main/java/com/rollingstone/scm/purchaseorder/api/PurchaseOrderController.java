package com.rollingstone.scm.purchaseorder.api;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.rollingstone.scm.purchaseorder.common.web.ETags;
import com.rollingstone.scm.purchaseorder.common.web.PageResponse;
import com.rollingstone.scm.purchaseorder.engine.CommandRunner;
import com.rollingstone.scm.purchaseorder.engine.ExpectedReceipts;
import com.rollingstone.scm.purchaseorder.engine.OrderControlService;
import com.rollingstone.scm.purchaseorder.engine.OrderQueries;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.AckBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.CancellationBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ChangeBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.CommentBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.HoldBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.OrderBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ReceiptBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ResolveBody;
import com.rollingstone.scm.purchaseorder.engine.OrderSearch;
import com.rollingstone.scm.purchaseorder.engine.OrderService;
import com.rollingstone.scm.purchaseorder.engine.ReceiptService;
import com.rollingstone.scm.purchaseorder.tenant.TenantContext;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Purchase orders", description = "Create, submit, approve (amount tiers), issue, acknowledge, change, cancel, hold, receive and close purchase orders")
public class PurchaseOrderController {

    private static final String KEY = "Idempotency-Key";
    private static final String TENANT = TenantContext.HEADER;
    private static final String SOURCE = CommandRunner.SOURCE_HEADER;

    private final OrderQueries queries;
    private final OrderService orders;
    private final OrderControlService control;
    private final ReceiptService receipts;

    public PurchaseOrderController(OrderQueries queries, OrderService orders, OrderControlService control, ReceiptService receipts) {
        this.queries = queries;
        this.orders = orders;
        this.control = control;
        this.receipts = receipts;
    }

    private static String comment(CommentBody body) {
        return body == null ? null : body.comment();
    }

    private static ResponseEntity<Map<String, Object>> withVersion(Map<String, Object> v) {
        return ETags.ok(v, ((Number) v.get("version")).longValue());
    }

    // ------------------------------------------------------------------ reads

    @GetMapping("/dashboard")
    @Operation(summary = "Orders by status, value waiting for approval and open, overdue deliveries, discrepancies, holds")
    public Map<String, Object> dashboard(@RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.dashboard(tenant);
    }

    @GetMapping("/purchase-orders")
    @Operation(summary = "Purchase orders, newest first. status: DRAFT, PENDING_APPROVAL, APPROVED, ISSUED, ACKNOWLEDGED, PARTIALLY_RECEIVED, RECEIVED, CLOSED, CANCELLED. "
            + "item: exact item code on a line; each order then lists that item's deliveries, and itemTotals its quantities per status and facility. q: part of an order number, supplier, item code or supplier SKU")
    public OrderSearch list(@RequestParam(required = false) String status, @RequestParam(required = false) String supplier,
                                                  @RequestParam(required = false) String buyer, @RequestParam(required = false) String item,
                                                  @RequestParam(required = false) String q,
                                                  @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                  @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.list(tenant, status, supplier, buyer, item, q, page, size);
    }

    @GetMapping("/purchase-orders/awaiting-my-approval")
    @Operation(summary = "Orders whose next approval stage you may decide")
    public List<Map<String, Object>> awaiting(@RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.awaitingMyApproval(tenant);
    }

    @GetMapping("/purchase-orders/{number}")
    @Operation(summary = "One order with lines, schedules, taxes, charges, approvals, revisions, acknowledgments, cancellations, holds, receipts, discrepancies and history (ETag)")
    public ResponseEntity<Map<String, Object>> get(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.get(tenant, number));
    }

    @GetMapping("/purchase-orders/{number}/revisions/{revision}")
    @Operation(summary = "What the supplier received at an issue: the stored snapshot, its SHA-256 and whether it still matches")
    public Map<String, Object> revision(@PathVariable String number, @PathVariable int revision,
                                        @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.revision(tenant, number, revision);
    }

    @GetMapping("/expected-receipts")
    @Operation(summary = "Open deliveries of issued orders by facility, item and due date (confirmed or requested): what receiving should expect. "
            + "totals: open quantity per item on the page, over every matching delivery")
    public ExpectedReceipts expected(@RequestParam(required = false) String facility, @RequestParam(required = false) String item,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                     @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.expected(tenant, facility, item, from, to, page, size);
    }

    // ------------------------------------------------------------------ create and edit

    @PostMapping("/purchase-orders")
    @Operation(summary = "Create a DRAFT order; you are its buyer. Prices default to the supplier's contract price. Idempotency-Key")
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody OrderBody body, @RequestHeader(value = KEY, required = false) String key,
                                                      @RequestHeader(value = SOURCE, required = false) String source,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = orders.create(tenant, body, key, source);
        Map<String, Object> v = queries.byId(tenant, r.id());
        return ResponseEntity.created(URI.create("/api/v1/purchase-orders/" + v.get("poNumber")))
                .header("Idempotent-Replayed", String.valueOf(r.replayed())).eTag(ETags.of(((Number) v.get("version")).longValue())).body(v);
    }

    @PutMapping("/purchase-orders/{number}")
    @Operation(summary = "Replace the whole content of a DRAFT (If-Match)")
    public ResponseEntity<Map<String, Object>> update(@PathVariable String number, @Valid @RequestBody OrderBody body,
                                                      @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.byId(tenant, orders.update(tenant, number, ifMatch, body)));
    }

    // ------------------------------------------------------------------ flow

    @PostMapping("/purchase-orders/{number}/submit")
    @Operation(summary = "DRAFT -> PENDING_APPROVAL (or APPROVED when the type needs no approval). Checks the supplier may be ordered from today")
    public ResponseEntity<Map<String, Object>> submit(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.byId(tenant, orders.submit(tenant, number, comment(body))));
    }

    @PostMapping("/purchase-orders/{number}/approve")
    @Operation(summary = "Approve the next stage (not the buyer or submitter; stage 2 above the type's threshold: a procurement manager who did not approve stage 1)")
    public ResponseEntity<Map<String, Object>> approve(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.byId(tenant, orders.approve(tenant, number, comment(body))));
    }

    @PostMapping("/purchase-orders/{number}/reject")
    @Operation(summary = "Reject the pending stage: back to DRAFT (comment required)")
    public ResponseEntity<Map<String, Object>> reject(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.byId(tenant, orders.reject(tenant, number, comment(body))));
    }

    @PostMapping("/purchase-orders/{number}/issue")
    @Operation(summary = "APPROVED -> ISSUED: send to the supplier; the content is kept as an immutable revision")
    public ResponseEntity<Map<String, Object>> issue(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.byId(tenant, orders.issue(tenant, number, comment(body))));
    }

    @PostMapping("/purchase-orders/{number}/acknowledgments")
    @Operation(summary = "Record the supplier's acknowledgment (ACCEPTED, PARTIAL, REJECTED, CHANGE_PROPOSED); X-Source-System names where it came from")
    public ResponseEntity<Map<String, Object>> acknowledge(@PathVariable String number, @Valid @RequestBody AckBody body,
                                                           @RequestHeader(value = SOURCE, required = false) String source,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.byId(tenant, orders.acknowledge(tenant, number, body, source)));
    }

    @PostMapping("/purchase-orders/{number}/changes")
    @Operation(summary = "Change an approved or issued order (quantities, prices, dates, new lines): a new revision, approved and issued again")
    public ResponseEntity<Map<String, Object>> change(@PathVariable String number, @Valid @RequestBody ChangeBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.byId(tenant, orders.change(tenant, number, body)));
    }

    @PostMapping("/purchase-orders/{number}/cancel")
    @Operation(summary = "Cancel the whole order before anything was received (comment required)")
    public ResponseEntity<Map<String, Object>> cancel(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.byId(tenant, orders.cancel(tenant, number, comment(body))));
    }

    @PostMapping("/purchase-orders/{number}/close")
    @Operation(summary = "Close a received order; a partly received one only within the under-receipt tolerance (SHORTAGE recorded)")
    public ResponseEntity<Map<String, Object>> close(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.byId(tenant, orders.close(tenant, number, comment(body))));
    }

    // ------------------------------------------------------------------ receipts

    @PostMapping("/purchase-orders/{number}/receipts")
    @Operation(summary = "Report a receipt, reversal or return on a line (receiptId + receiptLineRef: sent twice, counted once)")
    public ResponseEntity<Map<String, Object>> receive(@PathVariable String number, @Valid @RequestBody ReceiptBody body,
                                                       @RequestHeader(value = KEY, required = false) String key,
                                                       @RequestHeader(value = SOURCE, required = false) String source,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = receipts.record(tenant, number, body, key, source);
        Map<String, Object> v = queries.get(tenant, number);
        v.put("receiptEventId", r.id());
        return ResponseEntity.status(r.replayed() ? 200 : 201).header("Idempotent-Replayed", String.valueOf(r.replayed())).body(v);
    }

    // ------------------------------------------------------------------ cancellations, holds, discrepancies

    @PostMapping("/purchase-orders/{number}/cancellation-requests")
    @Operation(summary = "Ask to cancel part of a line of an issued order; a procurement manager decides. Idempotency-Key")
    public ResponseEntity<Map<String, Object>> requestCancellation(@PathVariable String number, @Valid @RequestBody CancellationBody body,
                                                                   @RequestHeader(value = KEY, required = false) String key,
                                                                   @RequestHeader(value = SOURCE, required = false) String source,
                                                                   @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = control.requestCancellation(tenant, number, body, key, source);
        List<?> list = (List<?>) queries.get(tenant, number).get("cancellations");
        @SuppressWarnings("unchecked")
        Map<String, Object> created = (Map<String, Object>) list.getLast();
        return ResponseEntity.created(URI.create("/api/v1/cancellation-requests/" + created.get("requestNumber")))
                .header("Idempotent-Replayed", String.valueOf(r.replayed())).body(created);
    }

    @GetMapping("/cancellation-requests")
    @Operation(summary = "Cancellation requests, newest first. status: REQUESTED, REJECTED, APPLIED")
    public PageResponse<Map<String, Object>> cancellations(@RequestParam(required = false) String status,
                                                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.cancellations(tenant, status, page, size);
    }

    @GetMapping("/cancellation-requests/{requestNumber}")
    public Map<String, Object> cancellation(@PathVariable String requestNumber, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.cancellation(tenant, requestNumber);
    }

    @PostMapping("/cancellation-requests/{requestNumber}/approve")
    @Operation(summary = "Approve and apply (procurement manager, not the requester); never more than is still open")
    public ResponseEntity<Map<String, Object>> approveCancellation(@PathVariable String requestNumber,
                                                                   @Valid @RequestBody(required = false) CommentBody body,
                                                                   @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.byId(tenant, control.approveCancellation(tenant, requestNumber, comment(body))));
    }

    @PostMapping("/cancellation-requests/{requestNumber}/reject")
    @Operation(summary = "Reject (comment required)")
    public ResponseEntity<Map<String, Object>> rejectCancellation(@PathVariable String requestNumber,
                                                                  @Valid @RequestBody(required = false) CommentBody body,
                                                                  @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.byId(tenant, control.rejectCancellation(tenant, requestNumber, comment(body))));
    }

    @PostMapping("/purchase-orders/{number}/holds")
    @Operation(summary = "Place a hold (QUALITY, FINANCE, SUPPLIER, COMPLIANCE, OTHER): no approval, issue, change or receipt while active")
    public ResponseEntity<Map<String, Object>> hold(@PathVariable String number, @Valid @RequestBody HoldBody body,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        control.placeHold(tenant, number, body);
        return withVersion(queries.get(tenant, number));
    }

    @PostMapping("/purchase-orders/{number}/holds/{holdId}/release")
    @Operation(summary = "Release a hold")
    public ResponseEntity<Map<String, Object>> release(@PathVariable String number, @PathVariable long holdId,
                                                       @Valid @RequestBody(required = false) CommentBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        control.releaseHold(tenant, number, holdId, comment(body));
        return withVersion(queries.get(tenant, number));
    }

    @GetMapping("/discrepancies")
    @Operation(summary = "Receipt discrepancies, newest first. status: OPEN, INVESTIGATING, RESOLVED, WAIVED")
    public PageResponse<Map<String, Object>> discrepancies(@RequestParam(required = false) String status,
                                                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.discrepancies(tenant, status, page, size);
    }

    @PostMapping("/discrepancies/{id}/resolve")
    @Operation(summary = "INVESTIGATING, RESOLVED or WAIVED (a note for the last two)")
    public Map<String, Object> resolve(@PathVariable long id, @Valid @RequestBody ResolveBody body,
                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.discrepancy(tenant, control.resolveDiscrepancy(tenant, id, body));
    }
}
