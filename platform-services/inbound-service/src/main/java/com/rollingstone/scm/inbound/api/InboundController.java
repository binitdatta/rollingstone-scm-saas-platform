package com.rollingstone.scm.inbound.api;

import java.net.URI;
import java.util.Map;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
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

import com.rollingstone.scm.inbound.common.web.ETags;
import com.rollingstone.scm.inbound.common.web.PageResponse;
import com.rollingstone.scm.inbound.engine.AsnService;
import com.rollingstone.scm.inbound.engine.CommandRunner;
import com.rollingstone.scm.inbound.engine.InboundOrderService;
import com.rollingstone.scm.inbound.engine.InboundQueries;
import com.rollingstone.scm.inbound.engine.InboundRequests.AsnBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.CommentBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.InboundOrderBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.OpenReceiptBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.PutawayBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.ReasonBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.ReceiptLineBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.ResolveBody;
import com.rollingstone.scm.inbound.engine.PutawayService;
import com.rollingstone.scm.inbound.engine.ReceiptDispatcher;
import com.rollingstone.scm.inbound.engine.ReceivingService;
import com.rollingstone.scm.inbound.tenant.TenantContext;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Inbound", description = "ASNs, inbound orders, receipts (command log to inventory and purchasing), putaway and discrepancies")
public class InboundController {

    private static final String KEY = "Idempotency-Key";
    private static final String TENANT = TenantContext.HEADER;
    private static final String SOURCE = CommandRunner.SOURCE_HEADER;

    private final InboundQueries queries;
    private final AsnService asnService;
    private final InboundOrderService orderService;
    private final ReceivingService receiving;
    private final ReceiptDispatcher dispatcher;
    private final PutawayService putaway;

    public InboundController(InboundQueries queries, AsnService asnService, InboundOrderService orderService, ReceivingService receiving,
                             ReceiptDispatcher dispatcher, PutawayService putaway) {
        this.queries = queries;
        this.asnService = asnService;
        this.orderService = orderService;
        this.receiving = receiving;
        this.dispatcher = dispatcher;
        this.putaway = putaway;
    }

    private static String comment(CommentBody body) {
        return body == null ? null : body.comment();
    }

    private static ResponseEntity<Map<String, Object>> withVersion(Map<String, Object> v) {
        return ETags.ok(v, ((Number) v.get("version")).longValue());
    }

    private static ResponseEntity<Map<String, Object>> created(String location, CommandRunner.Result r, Map<String, Object> v) {
        long version = ((Number) v.get("version")).longValue();
        return (r.replayed() ? ResponseEntity.ok() : ResponseEntity.created(URI.create(location)))
                .header("Idempotent-Replayed", String.valueOf(r.replayed())).eTag(ETags.of(version)).body(v);
    }

    // ------------------------------------------------------------------ dashboard

    @GetMapping("/dashboard")
    @Operation(summary = "Counts: ASNs, inbound orders, receipts, commands, putaway tasks, discrepancies")
    public Map<String, Object> dashboard(@RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.dashboard(tenant);
    }

    // ------------------------------------------------------------------ ASNs

    @GetMapping("/asns")
    @Operation(summary = "ASNs. status: ANNOUNCED, ARRIVED, RECEIVING, RECEIVED, CLOSED, CANCELLED")
    public PageResponse<Map<String, Object>> asns(@RequestParam(required = false) String status, @RequestParam(required = false) String supplier,
                                                  @RequestParam(required = false) String facility, @RequestParam(required = false) String q,
                                                  @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                  @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.asns(tenant, status, supplier, facility, q, page, size);
    }

    @PostMapping("/asns")
    @Operation(summary = "Announce a shipment (ASN), checked against the live purchase orders. Idempotency-Key")
    public ResponseEntity<Map<String, Object>> createAsn(@Valid @RequestBody AsnBody body, @RequestHeader(value = KEY, required = false) String key,
                                                         @RequestHeader(value = SOURCE, required = false) String source,
                                                         @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = asnService.create(tenant, body, key, source);
        Map<String, Object> v = queries.asnById(r.id());
        return created("/api/v1/asns/" + v.get("asnNumber"), r, v);
    }

    @GetMapping("/asns/{number}")
    public ResponseEntity<Map<String, Object>> asn(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.asn(tenant, number));
    }

    @PutMapping("/asns/{number}")
    @Operation(summary = "Replace an ANNOUNCED ASN's content (new revision). If-Match")
    public ResponseEntity<Map<String, Object>> updateAsn(@PathVariable String number, @Valid @RequestBody AsnBody body,
                                                         @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                                         @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.asnById(asnService.update(tenant, number, body, ifMatch)));
    }

    @PostMapping("/asns/{number}/arrive")
    @Operation(summary = "The truck is at the dock: ANNOUNCED -> ARRIVED (RECEIVE)")
    public ResponseEntity<Map<String, Object>> arrive(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.asnById(asnService.arrive(tenant, number, comment(body))));
    }

    @PostMapping("/asns/{number}/cancel")
    @Operation(summary = "Cancel an ASN nothing was received against (ASN)")
    public ResponseEntity<Map<String, Object>> cancelAsn(@PathVariable String number, @Valid @RequestBody ReasonBody body,
                                                         @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.asnById(asnService.cancel(tenant, number, body)));
    }

    // ------------------------------------------------------------------ inbound orders

    @GetMapping("/inbound-orders")
    @Operation(summary = "Inbound orders. status: OPEN, RECEIVING, RECEIVED, CLOSED, CANCELLED")
    public PageResponse<Map<String, Object>> orders(@RequestParam(required = false) String status, @RequestParam(required = false) String facility,
                                                    @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page,
                                                    @RequestParam(defaultValue = "25") int size,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.orders(tenant, status, facility, q, page, size);
    }

    @PostMapping("/inbound-orders")
    @Operation(summary = "Expect goods: from an ASN (asnNumber) or a purchase order's open deliveries (poNumber). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> createOrder(@Valid @RequestBody InboundOrderBody body,
                                                           @RequestHeader(value = KEY, required = false) String key,
                                                           @RequestHeader(value = SOURCE, required = false) String source,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = orderService.create(tenant, body, key, source);
        Map<String, Object> v = queries.orderById(r.id());
        return created("/api/v1/inbound-orders/" + v.get("inboundNumber"), r, v);
    }

    @GetMapping("/inbound-orders/{number}")
    public ResponseEntity<Map<String, Object>> order(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.order(tenant, number));
    }

    @PostMapping("/inbound-orders/{number}/cancel")
    @Operation(summary = "Cancel an OPEN order without receipts (SUPERVISE; comment)")
    public ResponseEntity<Map<String, Object>> cancelOrder(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(orderService.cancel(tenant, number, comment(body))));
    }

    @PostMapping("/inbound-orders/{number}/close")
    @Operation(summary = "Close (SUPERVISE). Short needs a comment and records SHORTAGE discrepancies; the ASN closes too")
    public ResponseEntity<Map<String, Object>> closeOrder(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                          @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(orderService.close(tenant, number, comment(body))));
    }

    @PostMapping("/inbound-orders/{number}/receipts")
    @Operation(summary = "Open a receipt (start unloading). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> openReceipt(@PathVariable String number, @Valid @RequestBody(required = false) OpenReceiptBody body,
                                                           @RequestHeader(value = KEY, required = false) String key,
                                                           @RequestHeader(value = SOURCE, required = false) String source,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = receiving.open(tenant, number, body == null ? new OpenReceiptBody(null) : body, key, source);
        Map<String, Object> v = queries.receiptById(r.id());
        return created("/api/v1/receipts/" + v.get("receiptNumber"), r, v);
    }

    // ------------------------------------------------------------------ receipts

    @GetMapping("/receipts")
    @Operation(summary = "Receipts. status: OPEN, CONFIRMED, CANCELLED")
    public PageResponse<Map<String, Object>> receipts(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                                                      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.receipts(tenant, status, q, page, size);
    }

    @GetMapping("/receipts/{number}")
    @Operation(summary = "A receipt with its lines, the command log per line and target, discrepancies and putaway tasks")
    public ResponseEntity<Map<String, Object>> receipt(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.receipt(tenant, number));
    }

    @PostMapping("/receipts/{number}/lines")
    @Operation(summary = "Count a line (RECEIVE). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> addLine(@PathVariable String number, @Valid @RequestBody ReceiptLineBody body,
                                                       @RequestHeader(value = KEY, required = false) String key,
                                                       @RequestHeader(value = SOURCE, required = false) String source,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = receiving.addLine(tenant, number, body, key, source);
        return created("/api/v1/receipts/" + number, r, queries.receiptById(r.id()));
    }

    @DeleteMapping("/receipts/{number}/lines/{line}")
    @Operation(summary = "Take back a line counted by mistake (receipt still OPEN)")
    public ResponseEntity<Map<String, Object>> removeLine(@PathVariable String number, @PathVariable int line,
                                                          @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.receiptById(receiving.removeLine(tenant, number, line)));
    }

    @PostMapping("/receipts/{number}/confirm")
    @Operation(summary = "Confirm: writes the command log and sends it to inventory and purchasing at once (RECEIVE)")
    public ResponseEntity<Map<String, Object>> confirm(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.receiptById(receiving.confirm(tenant, number, comment(body))));
    }

    @PostMapping("/receipts/{number}/cancel")
    @Operation(summary = "Cancel an OPEN receipt (comment); nothing was sent anywhere")
    public ResponseEntity<Map<String, Object>> cancelReceipt(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                             @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.receiptById(receiving.cancel(tenant, number, comment(body))));
    }

    @PostMapping("/receipts/{number}/resend")
    @Operation(summary = "Send the receipt's FAILED commands again (SUPERVISE)")
    public ResponseEntity<Map<String, Object>> resend(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        dispatcher.resendReceipt(tenant, number);
        return withVersion(queries.receipt(tenant, number));
    }

    @GetMapping("/receipt-commands/failed")
    @Operation(summary = "FAILED commands: what a supervisor must look at")
    public PageResponse<Map<String, Object>> failed(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.failedCommands(tenant, page, size);
    }

    // ------------------------------------------------------------------ putaway

    @GetMapping("/putaway-tasks")
    @Operation(summary = "Putaway tasks. status: WAITING_STOCK, OPEN, IN_PROGRESS, COMPLETED, CANCELLED")
    public PageResponse<Map<String, Object>> tasks(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                                                   @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                   @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.tasks(tenant, status, q, page, size);
    }

    @GetMapping("/putaway-tasks/{number}")
    public ResponseEntity<Map<String, Object>> task(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.task(tenant, number));
    }

    @PostMapping("/putaway-tasks/{number}/confirm")
    @Operation(summary = "Scan at the destination: move (part of) the task's stock in inventory (PUTAWAY). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> confirmTask(@PathVariable String number, @Valid @RequestBody PutawayBody body,
                                                           @RequestHeader(value = KEY, required = false) String key,
                                                           @RequestHeader(value = SOURCE, required = false) String source,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = putaway.confirm(tenant, number, body, key, source);
        Map<String, Object> v = queries.taskByConfirmation(r.id());
        return ResponseEntity.ok().header("Idempotent-Replayed", String.valueOf(r.replayed())).eTag(ETags.of(((Number) v.get("version")).longValue())).body(v);
    }

    @PostMapping("/putaway-tasks/{number}/resend")
    @Operation(summary = "Send the task's FAILED moves again (SUPERVISE)")
    public ResponseEntity<Map<String, Object>> resendTask(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        dispatcher.resendPutaway(tenant, number);
        return withVersion(queries.task(tenant, number));
    }

    // ------------------------------------------------------------------ discrepancies

    @GetMapping("/discrepancies")
    @Operation(summary = "Receiving discrepancies. status: OPEN, INVESTIGATING, RESOLVED, WAIVED")
    public PageResponse<Map<String, Object>> discrepancies(@RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page,
                                                           @RequestParam(defaultValue = "25") int size,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.discrepancies(tenant, status, page, size);
    }

    @PostMapping("/discrepancies/{id}/resolve")
    @Operation(summary = "INVESTIGATING, RESOLVED or WAIVED (SUPERVISE; note for the last two)")
    public Map<String, Object> resolve(@PathVariable long id, @Valid @RequestBody ResolveBody body,
                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        putaway.resolve(tenant, id, body);
        return queries.discrepancy(tenant, id);
    }
}
