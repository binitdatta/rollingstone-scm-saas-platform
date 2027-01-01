package com.rollingstone.scm.shipping.api;

import java.util.Map;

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

import com.rollingstone.scm.shipping.common.web.ETags;
import com.rollingstone.scm.shipping.common.web.PageResponse;
import com.rollingstone.scm.shipping.engine.ShippingQueries;
import com.rollingstone.scm.shipping.engine.ShippingRequests.CarrierBody;
import com.rollingstone.scm.shipping.engine.ShippingRequests.CommentBody;
import com.rollingstone.scm.shipping.engine.ShippingRequests.WeightBody;
import com.rollingstone.scm.shipping.engine.ShippingService;
import com.rollingstone.scm.shipping.tenant.TenantContext;

/**
 * Shipments and manifests. Bodies are passed on unvalidated: the service upper-cases codes and drops blanks first, then
 * checks them (a pack bench terminal sends "sbx").
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Shipping", description = "Shipments from staged outbound orders: carrier service, package weights, booking and labels (carrier simulator),"
        + " void, manifests and their close (ship)")
public class ShippingController {

    private static final String TENANT = TenantContext.HEADER;

    private final ShippingQueries queries;
    private final ShippingService shipping;

    public ShippingController(ShippingQueries queries, ShippingService shipping) {
        this.queries = queries;
        this.shipping = shipping;
    }

    private static String comment(CommentBody body) {
        return body == null ? null : body.comment();
    }

    private static ResponseEntity<Map<String, Object>> withVersion(Map<String, Object> v) {
        return ETags.ok(v, ((Number) v.get("version")).longValue());
    }

    // ------------------------------------------------------------------ dashboard

    @GetMapping("/dashboard")
    @Operation(summary = "Counts: shipments by status, open and closed manifests, open shipping exceptions")
    public Map<String, Object> dashboard(@RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.dashboard(tenant);
    }

    // ------------------------------------------------------------------ shipments

    @GetMapping("/shipments")
    @Operation(summary = "Shipments, newest first. status: OPEN, BOOKED, MANIFESTED, SHIPPED; mode: PARCEL, FREIGHT (on a truck load); q = shipment number or customer")
    public PageResponse<Map<String, Object>> shipments(@RequestParam(required = false) String status, @RequestParam(required = false) String mode,
                                                       @RequestParam(required = false) String facility,
                                                       @RequestParam(required = false) String carrier, @RequestParam(required = false) String q,
                                                       @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.shipments(tenant, status, mode, facility, carrier, q, page, size);
    }

    @GetMapping("/shipments/{number}")
    @Operation(summary = "A shipment: the outbound order, lines (base unit), ship-to, packages with weights, labels and manifest, bookings,"
            + " ship confirmation, exceptions, history")
    public ResponseEntity<Map<String, Object>> shipment(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.shipment(tenant, number));
    }

    @GetMapping("/shipments/by-outbound/{outboundNumber}")
    @Operation(summary = "The shipment of an outbound order of warehouse-outbound-service (404 until it is staged and arrived)")
    public ResponseEntity<Map<String, Object>> shipmentOfOutbound(@PathVariable String outboundNumber,
                                                                  @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.shipmentOfOutbound(tenant, outboundNumber));
    }

    @PutMapping("/shipments/{number}/carrier")
    @Operation(summary = "Choose the parcel carrier service of an OPEN shipment, checked with carrier-master (SHIP)")
    public ResponseEntity<Map<String, Object>> carrier(@PathVariable String number, @RequestBody(required = false) CarrierBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.shipmentById(shipping.chooseCarrier(tenant, number, body)));
    }

    @PostMapping("/shipments/{number}/packages/{packageCode}/weight")
    @Operation(summary = "What a package of an OPEN shipment weighs: weight + weightUom KG or LB (SHIP)")
    public ResponseEntity<Map<String, Object>> weigh(@PathVariable String number, @PathVariable String packageCode,
                                                     @RequestBody(required = false) WeightBody body,
                                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.shipmentById(shipping.weigh(tenant, number, packageCode, body)));
    }

    @PostMapping("/shipments/{number}/book")
    @Operation(summary = "Book an OPEN shipment with its carrier service (carrier simulator): labels with tracking numbers, BOOKED; a refusal"
            + " is kept with a shipping exception and answered 422 CARRIER_REFUSED (SHIP)")
    public ResponseEntity<Map<String, Object>> book(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.shipmentById(shipping.book(tenant, number)));
    }

    @PostMapping("/shipments/{number}/void-booking")
    @Operation(summary = "Void the booking of a BOOKED shipment: labels void, back to OPEN (SUPERVISE)")
    public ResponseEntity<Map<String, Object>> voidBooking(@PathVariable String number, @RequestBody(required = false) CommentBody body,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.shipmentById(shipping.voidBooking(tenant, number, comment(body))));
    }

    @PostMapping("/shipments/{number}/manifest")
    @Operation(summary = "Put a BOOKED shipment on its carrier's OPEN manifest at the facility (opened when there is none) (SHIP)")
    public ResponseEntity<Map<String, Object>> manifest(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.shipmentById(shipping.manifest(tenant, number)));
    }

    @PostMapping("/shipments/{number}/exceptions/{exceptionId}/resolve")
    @Operation(summary = "Mark an OPEN shipping exception RESOLVED (SUPERVISE)")
    public ResponseEntity<Map<String, Object>> resolve(@PathVariable String number, @PathVariable long exceptionId,
                                                       @RequestBody(required = false) CommentBody body,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.shipmentById(shipping.resolveException(tenant, number, exceptionId, comment(body))));
    }

    // ------------------------------------------------------------------ manifests

    @GetMapping("/manifests")
    @Operation(summary = "Manifests, newest first. status: OPEN, CLOSED")
    public PageResponse<Map<String, Object>> manifests(@RequestParam(required = false) String status, @RequestParam(required = false) String carrier,
                                                       @RequestParam(required = false) String q,
                                                       @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.manifests(tenant, status, carrier, q, page, size);
    }

    @GetMapping("/manifests/{number}")
    @Operation(summary = "A manifest: its shipments and their packages with tracking numbers, total weight")
    public ResponseEntity<Map<String, Object>> manifestDetail(@PathVariable String number,
                                                              @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.manifest(tenant, number));
    }

    @PostMapping("/manifests/{number}/close")
    @Operation(summary = "Close an OPEN manifest (the carrier collected it): every shipment on it is confirmed SHIPPED (SUPERVISE)")
    public ResponseEntity<Map<String, Object>> close(@PathVariable String number, @RequestBody(required = false) CommentBody body,
                                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        return withVersion(queries.manifestById(shipping.closeManifest(tenant, number, comment(body))));
    }

    // ------------------------------------------------------------------ follow-up, carriers

    @GetMapping("/shipping-exceptions")
    @Operation(summary = "Open shipping exceptions (carrier refusals), newest first: the supervisor's work list")
    public PageResponse<Map<String, Object>> exceptions(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                        @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.openExceptions(tenant, page, size);
    }

    @GetMapping("/carriers/{carrierCode}/services")
    @Operation(summary = "A carrier's services as carrier-master-service describes them, with whether shipping can book each")
    public Map<String, Object> carrierServices(@PathVariable String carrierCode, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.carrierServices(tenant, carrierCode);
    }
}
