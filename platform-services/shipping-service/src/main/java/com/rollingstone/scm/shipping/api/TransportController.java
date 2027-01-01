package com.rollingstone.scm.shipping.api;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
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

import com.rollingstone.scm.shipping.common.web.ETags;
import com.rollingstone.scm.shipping.common.web.PageResponse;
import com.rollingstone.scm.shipping.engine.CommandRunner;
import com.rollingstone.scm.shipping.engine.ShippingRequests.CommentBody;
import com.rollingstone.scm.shipping.tenant.TenantContext;
import com.rollingstone.scm.shipping.transport.LoadQueries;
import com.rollingstone.scm.shipping.transport.LoadRequests.AnswerBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.DeliveryBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.DepartBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.InvoiceBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.PackageBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.PlanBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.ReplanBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.TenderBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.TrackingBody;
import com.rollingstone.scm.shipping.transport.LoadService;

/** Truck loads. Bodies are passed on unvalidated: the service upper-cases codes and drops blanks first, then checks them. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Transportation", description = "Shipments that go by truck: plan a load, compare the contract prices, offer it, load it, follow it to the signed"
        + " delivery, check the carrier's invoice")
public class TransportController {

    private static final String TENANT = TenantContext.HEADER;

    private final LoadQueries queries;
    private final LoadService loads;

    public TransportController(LoadQueries queries, LoadService loads) {
        this.queries = queries;
        this.loads = loads;
    }

    private ResponseEntity<Map<String, Object>> show(long id) {
        return withVersion(queries.loadById(id));
    }

    private static ResponseEntity<Map<String, Object>> withVersion(Map<String, Object> v) {
        return ETags.ok(v, ((Number) v.get("version")).longValue());
    }

    private static String comment(CommentBody b) {
        return b == null ? null : b.comment();
    }

    @GetMapping("/transport/dashboard")
    @Operation(summary = "Counts: loads by status, late loads, open delivery problems, freight invoices to decide")
    public Map<String, Object> dashboard(@RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.dashboard(tenant);
    }

    @GetMapping("/transport/waiting")
    @Operation(summary = "OPEN shipments on no load, with weight and address: what can be planned")
    public PageResponse<Map<String, Object>> waiting(@RequestParam(required = false) String facility, @RequestParam(defaultValue = "0") int page,
                                                     @RequestParam(defaultValue = "50") int size, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.waiting(tenant, facility, page, size);
    }

    @GetMapping("/loads")
    @Operation(summary = "Loads, newest first. status: PLANNED, TENDERED, BOOKED, LOADING, IN_TRANSIT, DELIVERED, CLOSED, CANCELLED; work: LATE, PROBLEMS,"
            + " INVOICE; q = load, shipment, order or the carrier's reference")
    public PageResponse<Map<String, Object>> list(@RequestParam(required = false) String status, @RequestParam(required = false) String carrier,
                                                  @RequestParam(required = false) String q, @RequestParam(required = false) String work,
                                                  @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                  @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.loads(tenant, status, carrier, q, work, page, size);
    }

    @PostMapping("/loads")
    @Operation(summary = "Plan a load of weighed OPEN shipments: one facility, one delivery area (PLAN_TRANSPORT). Needs an"
            + " Idempotency-Key: the same request again returns the same load")
    public ResponseEntity<Map<String, Object>> plan(@RequestBody(required = false) PlanBody body,
                                                    @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = loads.plan(tenant, idempotencyKey, body);
        Map<String, Object> v = queries.loadById(r.id());
        return ResponseEntity.status(r.replayed() ? 200 : 201).header("Idempotent-Replayed", String.valueOf(r.replayed())).header("Location", "/api/v1/loads/" + v.get("loadNumber")).body(v);
    }

    @GetMapping("/loads/{number}")
    @Operation(summary = "A load: stops with shipments and packages, tenders, progress, delivery problems, invoices, history")
    public ResponseEntity<Map<String, Object>> load(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.load(tenant, number));
    }

    @PutMapping("/loads/{number}/pickup")
    @Operation(summary = "Another pick-up day or number of pallets while PLANNED (PLAN_TRANSPORT)")
    public ResponseEntity<Map<String, Object>> replan(@PathVariable String number, @RequestBody(required = false) ReplanBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.replan(tenant, number, body));
    }

    @GetMapping("/loads/{number}/quotes")
    @Operation(summary = "What every freight carrier on the lane asks by contract, cheapest first; those that cannot take it with the reason")
    public List<Map<String, Object>> quotes(@PathVariable String number, @RequestParam(required = false) BigDecimal fuelIndex,
                                            @RequestHeader(value = TENANT, required = false) String tenant) {
        return loads.quotes(tenant, number, fuelIndex);
    }

    @PostMapping("/loads/{number}/tenders")
    @Operation(summary = "Offer a PLANNED load to a carrier service at its contract price (PLAN_TRANSPORT)")
    public ResponseEntity<Map<String, Object>> tender(@PathVariable String number, @RequestBody(required = false) TenderBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.tender(tenant, number, body));
    }

    @PostMapping("/loads/{number}/tenders/{tenderNumber}/answer")
    @Operation(summary = "The carrier's answer: accepted with its reference (BOOKED) or declined with a reason (PLANNED again) (PLAN_TRANSPORT)")
    public ResponseEntity<Map<String, Object>> answer(@PathVariable String number, @PathVariable int tenderNumber, @RequestBody(required = false) AnswerBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.answer(tenant, number, tenderNumber, body));
    }

    @PostMapping("/loads/{number}/tenders/{tenderNumber}/withdraw")
    @Operation(summary = "Take an unanswered offer back (PLAN_TRANSPORT)")
    public ResponseEntity<Map<String, Object>> withdraw(@PathVariable String number, @PathVariable int tenderNumber, @RequestBody(required = false) CommentBody body,
                                                        @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.withdraw(tenant, number, tenderNumber, comment(body)));
    }

    @PostMapping("/loads/{number}/cancel")
    @Operation(summary = "Cancel a load before it departs: its shipments are OPEN again (PLAN_TRANSPORT)")
    public ResponseEntity<Map<String, Object>> cancel(@PathVariable String number, @RequestBody(required = false) CommentBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.cancel(tenant, number, comment(body)));
    }

    @PostMapping("/loads/{number}/shipments/{shipmentNumber}/remove")
    @Operation(summary = "One shipment stays behind (PLAN_TRANSPORT)")
    public ResponseEntity<Map<String, Object>> remove(@PathVariable String number, @PathVariable String shipmentNumber, @RequestBody(required = false) CommentBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.takeOff(tenant, number, shipmentNumber, comment(body)));
    }

    @PostMapping("/loads/{number}/packages")
    @Operation(summary = "A package is scanned onto the truck (SHIP)")
    public ResponseEntity<Map<String, Object>> loadPackage(@PathVariable String number, @RequestBody(required = false) PackageBody body,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.loadPackage(tenant, number, body));
    }

    @PostMapping("/loads/{number}/depart")
    @Operation(summary = "The truck leaves with every package on it: its shipments are SHIPPED (SUPERVISE)")
    public ResponseEntity<Map<String, Object>> depart(@PathVariable String number, @RequestBody(required = false) DepartBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.depart(tenant, number, body));
    }

    @PostMapping("/loads/{number}/tracking")
    @Operation(summary = "Progress or a delay with the new day of delivery (FOLLOW_TRANSPORT)")
    public ResponseEntity<Map<String, Object>> track(@PathVariable String number, @RequestBody(required = false) TrackingBody body,
                                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.track(tenant, number, body));
    }

    @PostMapping("/loads/{number}/stops/{stopNumber}/delivery")
    @Operation(summary = "The signed delivery of a stop: packages received, damaged and refused per shipment (FOLLOW_TRANSPORT)")
    public ResponseEntity<Map<String, Object>> deliver(@PathVariable String number, @PathVariable int stopNumber, @RequestBody(required = false) DeliveryBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.deliver(tenant, number, stopNumber, body));
    }

    @PostMapping("/loads/{number}/problems/{problemId}/settle")
    @Operation(summary = "How a delivery problem was settled (FOLLOW_TRANSPORT)")
    public ResponseEntity<Map<String, Object>> settle(@PathVariable String number, @PathVariable long problemId, @RequestBody(required = false) CommentBody body,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.settle(tenant, number, problemId, comment(body)));
    }

    @PostMapping("/loads/{number}/invoices")
    @Operation(summary = "The carrier's invoice of a DELIVERED load, compared with the agreed price (ENTER_FREIGHT_INVOICE)")
    public ResponseEntity<Map<String, Object>> invoice(@PathVariable String number, @RequestBody(required = false) InvoiceBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.invoice(tenant, number, body));
    }

    @PostMapping("/loads/{number}/invoices/{invoiceNumber}/approve")
    @Operation(summary = "Pay an invoice as it is; not by who made the deal or entered it (DECIDE_FREIGHT_INVOICE)")
    public ResponseEntity<Map<String, Object>> approve(@PathVariable String number, @PathVariable String invoiceNumber, @RequestBody(required = false) CommentBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.decide(tenant, number, invoiceNumber, true, comment(body)));
    }

    @PostMapping("/loads/{number}/invoices/{invoiceNumber}/dispute")
    @Operation(summary = "Refuse an invoice: the carrier must send a corrected one (DECIDE_FREIGHT_INVOICE)")
    public ResponseEntity<Map<String, Object>> dispute(@PathVariable String number, @PathVariable String invoiceNumber, @RequestBody(required = false) CommentBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return show(loads.decide(tenant, number, invoiceNumber, false, comment(body)));
    }
}
