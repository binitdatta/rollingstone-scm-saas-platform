package com.rollingstone.scm.ordermanagement.api;

import java.net.URI;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import org.springframework.http.MediaType;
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

import com.rollingstone.scm.ordermanagement.common.web.ETags;
import com.rollingstone.scm.ordermanagement.common.web.PageResponse;
import com.rollingstone.scm.ordermanagement.engine.CommandRunner;
import com.rollingstone.scm.ordermanagement.engine.FulfillmentService;
import com.rollingstone.scm.ordermanagement.engine.InventoryDispatcher;
import com.rollingstone.scm.ordermanagement.engine.OrderQueries;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.CancelBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.CancelLineBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.ExpectedSupplyBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.ReallocateBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.CommentBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.HoldBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.OrderBody;
import com.rollingstone.scm.ordermanagement.engine.OrderService;
import com.rollingstone.scm.ordermanagement.tenant.TenantContext;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Orders", description = "Customer orders: draft, place (inventory reservations), holds, cancel, release to the warehouse (warehouse-outbound picks and ships)")
public class OrderController {

    private static final String KEY = "Idempotency-Key";
    private static final String TENANT = TenantContext.HEADER;
    private static final String SOURCE = CommandRunner.SOURCE_HEADER;

    private final OrderQueries queries;
    private final OrderService orders;
    private final FulfillmentService fulfillment;
    private final InventoryDispatcher dispatcher;

    public OrderController(OrderQueries queries, OrderService orders, FulfillmentService fulfillment, InventoryDispatcher dispatcher) {
        this.queries = queries;
        this.orders = orders;
        this.fulfillment = fulfillment;
        this.dispatcher = dispatcher;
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
    @Operation(summary = "Counts: orders by status, active holds, open backorders, inventory commands, fulfillment orders")
    public Map<String, Object> dashboard(@RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.dashboard(tenant);
    }

    // ------------------------------------------------------------------ orders

    @GetMapping("/orders")
    @Operation(summary = "Orders. status: DRAFT, PLACED, ALLOCATED, PARTIALLY_ALLOCATED, BACKORDERED, RELEASED, PARTIALLY_SHIPPED, SHIPPED, CLOSED, CANCELLED")
    public PageResponse<Map<String, Object>> list(@RequestParam(required = false) String status, @RequestParam(required = false) String channel,
                                                  @RequestParam(required = false) String customer, @RequestParam(required = false) String q,
                                                  @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                  @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.orders(tenant, status, channel, customer, q, page, size);
    }

    @PostMapping("/orders")
    @Operation(summary = "A draft order: customer account, legal entity, currency, ship-to, delivery groups and priced lines (TAKE_ORDER). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody OrderBody body, @RequestHeader(value = KEY, required = false) String key,
                                                      @RequestHeader(value = SOURCE, required = false) String source,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = orders.create(tenant, body, key, source);
        Map<String, Object> v = queries.orderById(r.id());
        return created("/api/v1/orders/" + v.get("orderNumber"), r, v);
    }

    @GetMapping("/orders/{number}")
    @Operation(summary = "An order with its lines, reservations, backorders, holds, fulfillment orders, inventory commands and history")
    public ResponseEntity<Map<String, Object>> get(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.order(tenant, number));
    }

    @PutMapping("/orders/{number}")
    @Operation(summary = "Replace a DRAFT's content (TAKE_ORDER). If-Match")
    public ResponseEntity<Map<String, Object>> update(@PathVariable String number, @Valid @RequestBody OrderBody body,
                                                      @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(orders.update(tenant, number, body, ifMatch)));
    }

    @GetMapping(value = "/orders/{number}/revisions/{revision}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "The order as it was placed (revision 1), as stored")
    public String revision(@PathVariable String number, @PathVariable int revision, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.revision(tenant, number, revision);
    }

    @PostMapping("/orders/{number}/place")
    @Operation(summary = "Place a DRAFT: customer readiness (credit problem = CREDIT hold), then one inventory reservation per line (TAKE_ORDER)")
    public ResponseEntity<Map<String, Object>> place(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(orders.place(tenant, number, comment(body))));
    }

    @PostMapping("/orders/{number}/cancel")
    @Operation(summary = "Cancel an order: a DRAFT (TAKE_ORDER), or everything open of a placed one, stock given back (MANAGE)")
    public ResponseEntity<Map<String, Object>> cancel(@PathVariable String number, @Valid @RequestBody CancelBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(orders.cancel(tenant, number, body.reasonCode(), body.comment())));
    }

    @PostMapping("/orders/{number}/cancel-line")
    @Operation(summary = "Cancel (part of) a placed line: backorders first, then reserved stock is given back (MANAGE). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> cancelLine(@PathVariable String number, @Valid @RequestBody CancelLineBody body,
                                                          @RequestHeader(value = KEY, required = false) String key,
                                                          @RequestHeader(value = SOURCE, required = false) String source,
                                                          @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = orders.cancelLine(tenant, number, body, key, source);
        return withVersion(queries.orderById(r.id()));
    }

    @PostMapping("/orders/{number}/holds")
    @Operation(summary = "Put a placed order on hold: CREDIT, FRAUD, CUSTOMER or MANUAL (HOLD)")
    public ResponseEntity<Map<String, Object>> hold(@PathVariable String number, @Valid @RequestBody HoldBody body,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(orders.hold(tenant, number, body)));
    }

    @PostMapping("/orders/{number}/holds/{holdType}/release")
    @Operation(summary = "Release the active hold of a type (HOLD)")
    public ResponseEntity<Map<String, Object>> releaseHold(@PathVariable String number, @PathVariable String holdType,
                                                           @Valid @RequestBody(required = false) CommentBody body,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(orders.releaseHold(tenant, number, holdType, comment(body))));
    }

    @PostMapping("/orders/{number}/release")
    @Operation(summary = "Release reserved stock to the warehouse: one fulfillment order per delivery group (MANAGE). Not on hold")
    public ResponseEntity<Map<String, Object>> release(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        List<Long> made = fulfillment.release(tenant, number, comment(body));
        Map<String, Object> v = queries.order(tenant, number);
        v.put("released", made.size());
        return withVersion(v);
    }

    @PostMapping("/orders/{number}/expected-supply")
    @Operation(summary = "Record the day stock for the open backorders is expected (MANAGE)")
    public ResponseEntity<Map<String, Object>> expectSupply(@PathVariable String number, @Valid @RequestBody ExpectedSupplyBody body,
                                                            @RequestHeader(value = TENANT, required = false) String tenant) {
        fulfillment.expectSupply(tenant, number, body);
        return withVersion(queries.order(tenant, number));
    }

    @PostMapping("/orders/{number}/reallocate")
    @Operation(summary = "Ask inventory again for every open backorder, at its own facility or at shipFromFacilityCode (MANAGE)")
    public ResponseEntity<Map<String, Object>> reallocate(@PathVariable String number, @Valid @RequestBody(required = false) ReallocateBody body,
                                                          @RequestHeader(value = TENANT, required = false) String tenant) {
        int n = fulfillment.reallocate(tenant, number, body);
        Map<String, Object> v = queries.order(tenant, number);
        v.put("reallocated", n);
        return withVersion(v);
    }

    @PostMapping("/orders/{number}/resend")
    @Operation(summary = "Send the order's FAILED inventory commands again (MANAGE)")
    public ResponseEntity<Map<String, Object>> resend(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        int n = dispatcher.resend(tenant, number);
        Map<String, Object> v = queries.order(tenant, number);
        v.put("resent", n);
        return withVersion(v);
    }

    @PostMapping("/orders/{number}/close")
    @Operation(summary = "Close a SHIPPED order (MANAGE)")
    public ResponseEntity<Map<String, Object>> close(@PathVariable String number, @Valid @RequestBody(required = false) CommentBody body,
                                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.orderById(orders.close(tenant, number, comment(body))));
    }

    // ------------------------------------------------------------------ fulfillment orders

    @GetMapping("/fulfillment-orders")
    @Operation(summary = "Fulfillment orders. status: RELEASED, PARTIALLY_SHIPPED, SHIPPED, CANCELLED")
    public PageResponse<Map<String, Object>> fulfillments(@RequestParam(required = false) String status, @RequestParam(required = false) String facility,
                                                          @RequestParam(required = false) String q,
                                                          @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                          @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.fulfillments(tenant, status, facility, q, page, size);
    }

    @GetMapping("/fulfillment-orders/{number}")
    public ResponseEntity<Map<String, Object>> fulfillmentOrder(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.fulfillment(tenant, number));
    }

    @PostMapping("/fulfillment-orders/{number}/resend-handoff")
    @Operation(summary = "Publish FulfillmentReleased again for a hand-off warehouse-outbound has not accepted yet (MANAGE); same command id")
    public ResponseEntity<Map<String, Object>> resendHandoff(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.fulfillmentById(fulfillment.resendHandoff(tenant, number)));
    }

    // ------------------------------------------------------------------ follow-up lists

    @GetMapping("/backorders")
    @Operation(summary = "Open backorders of the tenant, newest first")
    public PageResponse<Map<String, Object>> backorders(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                        @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.backorders(tenant, page, size);
    }

    @GetMapping("/inventory-commands/failed")
    @Operation(summary = "FAILED inventory commands: an order manager fixes the cause, then resends them from the order")
    public PageResponse<Map<String, Object>> failed(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.failedCommands(tenant, page, size);
    }
}
