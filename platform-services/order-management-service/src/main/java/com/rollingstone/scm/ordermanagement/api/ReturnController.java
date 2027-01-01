package com.rollingstone.scm.ordermanagement.api;

import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.ordermanagement.common.web.PageResponse;
import com.rollingstone.scm.ordermanagement.engine.CommandRunner;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.CommentBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnDispatcher;
import com.rollingstone.scm.ordermanagement.returns.ReturnQueries;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.ChangeDispositionBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.CorrectBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.GradeBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.ReasonBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.ReceiveBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.RefundBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.ReturnBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.TransportBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnService;
import com.rollingstone.scm.ordermanagement.tenant.TenantContext;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Returns", description = "Customer returns: request, approval, arrival, grading, refund. Every step answers with the whole return")
public class ReturnController {

    private static final String TENANT = TenantContext.HEADER;
    private static final String KEY = "Idempotency-Key";
    private static final String SOURCE = CommandRunner.SOURCE_HEADER;

    private final ReturnService returns;
    private final ReturnQueries queries;
    private final ReturnDispatcher dispatcher;

    public ReturnController(ReturnService returns, ReturnQueries queries, ReturnDispatcher dispatcher) {
        this.returns = returns;
        this.queries = queries;
        this.dispatcher = dispatcher;
    }

    private ResponseEntity<Map<String, Object>> created(CommandRunner.Result r) {
        return ResponseEntity.status(r.replayed() ? HttpStatus.OK : HttpStatus.CREATED).header("Idempotent-Replayed", String.valueOf(r.replayed()))
                .body(queries.byId(r.id()));
    }

    @GetMapping("/returns")
    @Operation(summary = "Returns, newest first. work: APPROVE, RECEIVE, GRADE, REFUND, FAILED = what waits for somebody. q: return, order, customer or tracking number")
    public PageResponse<Map<String, Object>> list(@RequestParam(required = false) String status, @RequestParam(required = false) String facility,
                                                  @RequestParam(required = false) String work, @RequestParam(required = false) String q,
                                                  @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                  @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.list(tenant, status, facility, work, q, page, size);
    }

    @GetMapping("/returns/{rmaNumber}")
    @Operation(summary = "A return: lines, decisions, arrivals with their grades, refunds, what inventory was told, history")
    public Map<String, Object> get(@PathVariable String rmaNumber, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.get(tenant, rmaNumber);
    }

    @GetMapping("/returns/{rmaNumber}/shipped-lots")
    @Operation(summary = "The lots that left for each line of the return, for the dock to compare with the label: {line number: lots}")
    public Map<Integer, java.util.List<String>> shippedLots(@PathVariable String rmaNumber, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.shippedLots(tenant, rmaNumber);
    }

    @GetMapping("/orders/{orderNumber}/returnable")
    @Operation(summary = "What of an order can still come back, in base units, until when, and the return policy that applies")
    public Map<String, Object> returnable(@PathVariable String orderNumber, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.returnable(tenant, orderNumber);
    }

    @PostMapping("/returns")
    @Operation(summary = "Ask for the return of shipped goods (RETURN_REQUEST). AUTHORIZED at once within the policy, else REQUESTED. Needs an Idempotency-Key")
    public ResponseEntity<Map<String, Object>> request(@Valid @RequestBody ReturnBody body, @RequestHeader(value = KEY, required = false) String key,
                                                       @RequestHeader(value = SOURCE, required = false) String source,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return created(returns.request(tenant, body, key, source));
    }

    @PostMapping("/returns/{rmaNumber}/approve")
    @Operation(summary = "Authorize a return the policy did not (RETURN_APPROVE; not by the requester)")
    public Map<String, Object> approve(@PathVariable String rmaNumber, @Valid @RequestBody(required = false) CommentBody body,
                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.byId(returns.approve(tenant, rmaNumber, body == null ? null : body.comment()));
    }

    @PostMapping("/returns/{rmaNumber}/reject")
    @Operation(summary = "Refuse a requested return, with the reason (RETURN_APPROVE; not by the requester)")
    public Map<String, Object> reject(@PathVariable String rmaNumber, @Valid @RequestBody ReasonBody body,
                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.byId(returns.reject(tenant, rmaNumber, body));
    }

    @PostMapping("/returns/{rmaNumber}/cancel")
    @Operation(summary = "The customer keeps the goods; only while nothing has arrived (RETURN_REQUEST)")
    public Map<String, Object> cancel(@PathVariable String rmaNumber, @Valid @RequestBody ReasonBody body,
                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.byId(returns.cancel(tenant, rmaNumber, body));
    }

    @PostMapping("/returns/{rmaNumber}/transport")
    @Operation(summary = "Carrier and tracking number of the parcel coming back (RETURN_REQUEST)")
    public Map<String, Object> transport(@PathVariable String rmaNumber, @Valid @RequestBody TransportBody body,
                                         @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.byId(returns.track(tenant, rmaNumber, body));
    }

    @PostMapping("/returns/{rmaNumber}/receipts")
    @Operation(summary = "Goods arrived (RETURN_RECEIVE): inventory books them in status RETURNED. Needs an Idempotency-Key")
    public ResponseEntity<Map<String, Object>> receive(@PathVariable String rmaNumber, @Valid @RequestBody ReceiveBody body,
                                                       @RequestHeader(value = KEY, required = false) String key,
                                                       @RequestHeader(value = SOURCE, required = false) String source,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return created(returns.receive(tenant, rmaNumber, body, key, source));
    }

    @PostMapping("/returns/{rmaNumber}/arrivals/{receiptLineId}/correct")
    @Operation(summary = "Put the location, lot or serial numbers of an arrival inventory refused right and send it again (RETURN_RECEIVE)")
    public Map<String, Object> correct(@PathVariable String rmaNumber, @PathVariable long receiptLineId, @Valid @RequestBody CorrectBody body,
                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.byId(returns.correct(tenant, rmaNumber, receiptLineId, body));
    }

    @PostMapping("/returns/{rmaNumber}/arrivals/{receiptLineId}/withdraw")
    @Operation(summary = "Take back an arrival that was entered wrongly and that inventory refused (RETURN_RECEIVE)")
    public Map<String, Object> withdraw(@PathVariable String rmaNumber, @PathVariable long receiptLineId, @Valid @RequestBody ReasonBody body,
                                        @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.byId(returns.withdraw(tenant, rmaNumber, receiptLineId, body));
    }

    @PostMapping("/returns/{rmaNumber}/finish")
    @Operation(summary = "Nothing more is coming: the rest stays with the customer and is not refunded (RETURN_APPROVE)")
    public Map<String, Object> finish(@PathVariable String rmaNumber, @Valid @RequestBody ReasonBody body,
                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.byId(returns.finish(tenant, rmaNumber, body));
    }

    @PostMapping("/returns/{rmaNumber}/grades")
    @Operation(summary = "Grade goods A-D and decide: RESTOCK (A, B), REPAIR, RETURN_TO_VENDOR, SCRAP (not by the receiver) (RETURN_GRADE). Needs an Idempotency-Key")
    public ResponseEntity<Map<String, Object>> grade(@PathVariable String rmaNumber, @Valid @RequestBody GradeBody body,
                                                     @RequestHeader(value = KEY, required = false) String key,
                                                     @RequestHeader(value = SOURCE, required = false) String source,
                                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        return created(returns.grade(tenant, rmaNumber, body, key, source));
    }

    @PostMapping("/returns/{rmaNumber}/dispositions/{dispositionId}/change")
    @Operation(summary = "Decide again about goods whose disposition inventory refused (RETURN_GRADE)")
    public Map<String, Object> change(@PathVariable String rmaNumber, @PathVariable long dispositionId, @Valid @RequestBody ChangeDispositionBody body,
                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.byId(returns.changeDisposition(tenant, rmaNumber, dispositionId, body));
    }

    @PostMapping("/returns/{rmaNumber}/resend")
    @Operation(summary = "Send what inventory refused again, after the cause is gone (RETURN_RESEND)")
    public Map<String, Object> resend(@PathVariable String rmaNumber, @RequestHeader(value = TENANT, required = false) String tenant) {
        dispatcher.resend(tenant, rmaNumber);
        return queries.get(tenant, rmaNumber);
    }

    @PostMapping("/refunds/{refundNumber}/approve")
    @Operation(summary = "Pay a refund; less than worked out needs a comment (REFUND_APPROVE; not by the requester of the return)")
    public Map<String, Object> pay(@PathVariable String refundNumber, @Valid @RequestBody(required = false) RefundBody body,
                                   @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.byId(returns.payRefund(tenant, refundNumber, body));
    }

    @PostMapping("/refunds/{refundNumber}/reject")
    @Operation(summary = "Pay nothing back, with the reason (REFUND_APPROVE; not by the requester of the return)")
    public Map<String, Object> rejectRefund(@PathVariable String refundNumber, @Valid @RequestBody ReasonBody body,
                                            @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.byId(returns.rejectRefund(tenant, refundNumber, body));
    }
}
