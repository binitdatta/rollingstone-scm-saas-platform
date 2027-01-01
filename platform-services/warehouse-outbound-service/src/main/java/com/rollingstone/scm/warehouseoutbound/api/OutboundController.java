package com.rollingstone.scm.warehouseoutbound.api;

import java.util.Map;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.rollingstone.scm.warehouseoutbound.common.security.CurrentActor;
import com.rollingstone.scm.warehouseoutbound.common.web.ETags;
import com.rollingstone.scm.warehouseoutbound.common.web.PageResponse;
import com.rollingstone.scm.warehouseoutbound.engine.CommandRunner;
import com.rollingstone.scm.warehouseoutbound.engine.InventoryDispatcher;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundQueries;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.CancelBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.CancelLineBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.ClaimBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.CommentBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.ConfirmBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.HandoffBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.HoldBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.ShortBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundService;
import com.rollingstone.scm.warehouseoutbound.engine.PickingService;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantContext;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Outbound", description = "Outbound orders from order management: holds, cancel, release to picking, pick work (claim, confirm, short),"
        + " hand-off to staging; shipping-service ships")
public class OutboundController {

    private static final String KEY = "Idempotency-Key";
    private static final String TENANT = TenantContext.HEADER;
    private static final String SOURCE = CommandRunner.SOURCE_HEADER;

    private final OutboundQueries queries;
    private final OutboundService outbound;
    private final PickingService picking;
    private final InventoryDispatcher dispatcher;
    private final CurrentActor currentActor;

    public OutboundController(OutboundQueries queries, OutboundService outbound, PickingService picking, InventoryDispatcher dispatcher,
                              CurrentActor currentActor) {
        this.queries = queries;
        this.outbound = outbound;
        this.picking = picking;
        this.dispatcher = dispatcher;
        this.currentActor = currentActor;
    }

    private static String comment(CommentBody body) {
        return body == null ? null : body.comment();
    }

    private static ResponseEntity<Map<String, Object>> withVersion(Map<String, Object> v) {
        return ETags.ok(v, ((Number) v.get("version")).longValue());
    }

    // ------------------------------------------------------------------ dashboard

    @GetMapping("/dashboard")
    @Operation(summary = "Counts: outbound orders by status, active holds, pick work by status, open pick exceptions, inventory commands")
    public Map<String, Object> dashboard(@RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.dashboard(tenant);
    }

    // ------------------------------------------------------------------ outbound orders

    @GetMapping("/outbound-orders")
    @Operation(summary = "Outbound orders, newest first. status: RECEIVED, RELEASED, PICKING, PICKED, STAGED, SHIPPED, SHORTED, CANCELLED")
    public PageResponse<Map<String, Object>> orders(@RequestParam(required = false) String status, @RequestParam(required = false) String facility,
                                                    @RequestParam(required = false) String q,
                                                    @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.orders(tenant, status, facility, q, page, size);
    }

    @GetMapping("/outbound-orders/{number}")
    @Operation(summary = "An outbound order: lines (base unit), inventory's allocation totals, holds, pick runs and work, containers, commands, shipments, history")
    public ResponseEntity<Map<String, Object>> order(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.order(tenant, number));
    }

    @PostMapping("/outbound-orders/{number}/holds")
    @Operation(summary = "Put an outbound order on hold: MANUAL, QUALITY, CUSTOMER, CARRIER or INVENTORY (RELEASE). Blocks release, picking and ship")
    public ResponseEntity<Map<String, Object>> hold(@PathVariable String number, @Valid @RequestBody HoldBody body,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(outbound.hold(tenant, number, body)));
    }

    @PostMapping("/outbound-orders/{number}/holds/{holdType}/release")
    @Operation(summary = "Release the active hold of a type (RELEASE)")
    public ResponseEntity<Map<String, Object>> releaseHold(@PathVariable String number, @PathVariable String holdType,
                                                           @Valid @RequestBody(required = false) CommentBody body,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(outbound.releaseHold(tenant, number, holdType, comment(body))));
    }

    @PostMapping("/outbound-orders/{number}/lines/{lineNumber}/cancel")
    @Operation(summary = "Cancel (part of) a line of a RECEIVED order; inventory releases the reservation, order management backorders it (RELEASE)")
    public ResponseEntity<Map<String, Object>> cancelLine(@PathVariable String number, @PathVariable int lineNumber, @Valid @RequestBody CancelLineBody body,
                                                          @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(outbound.cancelLine(tenant, number, lineNumber, body)));
    }

    @PostMapping("/outbound-orders/{number}/cancel")
    @Operation(summary = "Cancel everything open on a RECEIVED order (RELEASE)")
    public ResponseEntity<Map<String, Object>> cancel(@PathVariable String number, @Valid @RequestBody CancelBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(outbound.cancel(tenant, number, body)));
    }

    @PostMapping("/outbound-orders/{number}/release")
    @Operation(summary = "Release a RECEIVED order to picking: one pick run, pick work per location, a pick line per reserved balance (RELEASE)."
            + " What inventory no longer holds is short at once")
    public ResponseEntity<Map<String, Object>> release(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(outbound.release(tenant, number, comment(body))));
    }

    @PostMapping("/outbound-orders/{number}/resend")
    @Operation(summary = "Send the order's FAILED inventory commands again (SUPERVISE)")
    public ResponseEntity<Map<String, Object>> resend(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        int n = dispatcher.resend(tenant, number);
        Map<String, Object> v = queries.order(tenant, number);
        v.put("resent", n);
        return withVersion(v);
    }

    // ------------------------------------------------------------------ pick work

    @GetMapping("/pick-work")
    @Operation(summary = "Pick work: what is still to do, most urgent first, then what is finished, newest first. status OPEN = free to take; mine=true = the caller's own; worker = a username")
    public PageResponse<Map<String, Object>> works(@RequestParam(required = false) String status, @RequestParam(required = false) String facility,
                                                   @RequestParam(required = false) String worker, @RequestParam(defaultValue = "false") boolean mine,
                                                   @RequestParam(required = false) String q,
                                                   @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                   @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.works(tenant, status, facility, mine ? currentActor.get().worker() : worker, q, page, size);
    }

    @GetMapping("/pick-work/{workNumber}")
    @Operation(summary = "Pick work: its pick lines (location, item, lot, quantity), confirmations, short picks, exceptions, history")
    public ResponseEntity<Map<String, Object>> work(@PathVariable String workNumber, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.work(tenant, workNumber));
    }

    @PostMapping("/pick-work/{workNumber}/claim")
    @Operation(summary = "Take pick work; a supervisor may give it to someone (worker = their username) (PICK)")
    public ResponseEntity<Map<String, Object>> claim(@PathVariable String workNumber, @Valid @RequestBody(required = false) ClaimBody body,
                                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.workById(picking.claim(tenant, workNumber, body == null ? new ClaimBody(null) : body)));
    }

    @PostMapping("/pick-work/{workNumber}/unassign")
    @Operation(summary = "Give ASSIGNED work back before anything is picked (PICK; a supervisor for anyone's)")
    public ResponseEntity<Map<String, Object>> unassign(@PathVariable String workNumber, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.workById(picking.unassign(tenant, workNumber)));
    }

    @PostMapping("/pick-work/{workNumber}/confirm")
    @Operation(summary = "Picked a quantity of a pick line into a container (tote barcode); inventory issues it from the balance (PICK). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> confirm(@PathVariable String workNumber, @RequestBody ConfirmBody body,
                                                       @RequestHeader(value = KEY, required = false) String key,
                                                       @RequestHeader(value = SOURCE, required = false) String source,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = picking.confirm(tenant, workNumber, body, key, source);
        Map<String, Object> v = queries.workById(r.id());
        return ResponseEntity.ok().header("Idempotent-Replayed", String.valueOf(r.replayed()))
                .eTag(ETags.of(((Number) v.get("version")).longValue())).body(v);
    }

    @PostMapping("/pick-work/{workNumber}/picks/{pickId}/serials")
    @Operation(summary = "Inventory refused a pick because of its serial numbers: say which units are in the tote; it is sent to inventory again (SUPERVISE)")
    public ResponseEntity<Map<String, Object>> correctSerials(@PathVariable String workNumber, @PathVariable long pickId,
                                                              @RequestBody com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.SerialsBody body,
                                                              @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.workById(picking.correctSerials(tenant, workNumber, pickId, body)));
    }

    @PostMapping("/pick-work/{workNumber}/short")
    @Operation(summary = "Report a pick line (part) short: NOT_FOUND, DAMAGED, QUALITY, WRONG_ITEM, OTHER; inventory releases it, order management backorders it (PICK)")
    public ResponseEntity<Map<String, Object>> shortPick(@PathVariable String workNumber, @Valid @RequestBody ShortBody body,
                                                         @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.workById(picking.shortPick(tenant, workNumber, body)));
    }

    // ------------------------------------------------------------------ containers

    @PostMapping("/containers/{barcode}/handoff")
    @Operation(summary = "Put an open container down at staging (default: the pick strategy's staging location) (PICK)")
    public ResponseEntity<Map<String, Object>> handoff(@PathVariable String barcode, @Valid @RequestBody(required = false) HandoffBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(picking.handoff(tenant, barcode, body == null ? new HandoffBody(null) : body)));
    }

    // ------------------------------------------------------------------ follow-up

    @GetMapping("/inventory-commands/failed")
    @Operation(summary = "FAILED inventory commands: a supervisor fixes the cause, then resends them from the outbound order")
    public PageResponse<Map<String, Object>> failed(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.failedCommands(tenant, page, size);
    }
}
