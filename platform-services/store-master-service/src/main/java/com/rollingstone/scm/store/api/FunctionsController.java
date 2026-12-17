package com.rollingstone.scm.store.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.store.catalog.HandlerRegistry;
import com.rollingstone.scm.store.functions.ExternalIdService;
import com.rollingstone.scm.store.functions.StoreFunctions;
import com.rollingstone.scm.store.functions.ValidationService;
import com.rollingstone.scm.store.tenant.TenantContext;

/** Read models and functions on top of the records: store profile, hours, readiness, deliveries, replenishment, fulfillment lookup, validation, external ids. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Functions", description = "Store profile and overview, hours and open-now, readiness, delivery slots, replenishment, item locations, "
        + "fulfillment store lookup, POS code resolution, cluster stores, validation and external ids")
public class FunctionsController {

    private final StoreFunctions functions;
    private final ValidationService validation;
    private final ExternalIdService externalIds;
    private final HandlerRegistry handlers;

    public FunctionsController(StoreFunctions functions, ValidationService validation, ExternalIdService externalIds, HandlerRegistry handlers) {
        this.functions = functions;
        this.validation = validation;
        this.externalIds = externalIds;
        this.handlers = handlers;
    }

    @GetMapping("/stores/{code}/profile")
    @Operation(summary = "Everything about one store: clusters, contacts, POS codes, departments, areas with shelves, hours and coming exceptions, "
            + "receiving limits, supply sources, delivery schedules, assortments, item stock levels and placements, fulfillment setup, readiness and open-now")
    public Map<String, Object> profile(@PathVariable String code, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.profile(tenant, code);
    }

    @GetMapping("/store-overview")
    @Operation(summary = "Every store with its trading status, local time, whether it is open now, its capabilities and readiness")
    public List<Map<String, Object>> overview(@RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.overview(tenant);
    }

    @GetMapping("/stores/{code}/hours")
    @Operation(summary = "Customer, fulfillment and receiving hours for the coming days (default 7 from today in the store), date exceptions applied")
    public Map<String, Object> hours(@PathVariable String code,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                     @RequestParam(defaultValue = "7") int days,
                                     @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.hours(tenant, code, from, days);
    }

    @GetMapping("/stores/{code}/open-now")
    @Operation(summary = "Whether the store is open for customers, fulfilling and receiving right now in its own time zone, and when it opens next")
    public Map<String, Object> openNow(@PathVariable String code, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.openNow(tenant, code);
    }

    @GetMapping("/stores/{code}/readiness")
    @Operation(summary = "Whether the store can trade today: blockers (an order or a truck would fail) and warnings, ACTIVE records only")
    public Map<String, Object> readiness(@PathVariable String code, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.readiness(tenant, code);
    }

    @GetMapping("/stores/{code}/delivery-slots")
    @Operation(summary = "Concrete delivery slots for the coming days (default 14): the weekly schedule, cancelled where the store does not receive")
    public Map<String, Object> deliverySlots(@PathVariable String code,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                             @RequestParam(defaultValue = "14") int days,
                                             @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.deliverySlots(tenant, code, from, days);
    }

    @GetMapping("/stores/{code}/replenishment")
    @Operation(summary = "What to order of an item given the stock on hand: quantity in order multiples up to max, the first-priority source "
            + "and the first delivery slot after its lead time")
    public Map<String, Object> replenishment(@PathVariable String code, @RequestParam String item, @RequestParam BigDecimal onHand,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate on,
                                             @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.replenishment(tenant, code, item, onHand, on);
    }

    @GetMapping("/stores/{code}/item-locations")
    @Operation(summary = "Where an item sits in the store today (shelf, area, department, facings) and its stock levels")
    public Map<String, Object> itemLocations(@PathVariable String code, @RequestParam String item,
                                             @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.itemLocations(tenant, code, item);
    }

    @GetMapping("/fulfillment-stores")
    @Operation(summary = "Which store serves a postal code for a service (SAME_DAY, SHIP_FROM_STORE, BOPIS, CURBSIDE): longest prefix, then "
            + "priority; eligible when trading with the capability on; past the cut-off it goes out the next day")
    public Map<String, Object> fulfillmentStores(@RequestParam String country, @RequestParam String postalCode, @RequestParam String service,
                                                 @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.fulfillmentStores(tenant, country, postalCode, service);
    }

    @GetMapping("/stores/resolve-pos")
    @Operation(summary = "Which store does a code in another system mean (e.g. POS store number 0001)? ACTIVE mappings only")
    public Map<String, Object> resolvePos(@RequestParam String system, @RequestParam String code,
                                          @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.resolvePos(tenant, system, code);
    }

    @GetMapping("/store-clusters/{code}/stores")
    @Operation(summary = "The stores in a cluster on a day (default today), ACTIVE memberships only")
    public Map<String, Object> clusterStores(@PathVariable String code,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate on,
                                             @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.clusterStores(tenant, code, on);
    }

    @PostMapping("/validate")
    @Operation(summary = "Bulk check that codes exist and are ACTIVE in the tenant (other services call this before storing store, store format or store cluster codes)")
    public ValidationService.Response validate(@Valid @RequestBody ValidationService.Request body,
                                               @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return validation.validate(tenant, body);
    }

    @PostMapping("/external-identifiers")
    @Operation(summary = "Link a record to its id in an external system")
    public ResponseEntity<ExternalIdService.Link> link(@Valid @RequestBody ExternalIdService.LinkRequest body,
                                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return ResponseEntity.status(HttpStatus.CREATED).body(externalIds.link(tenant, body));
    }

    @GetMapping("/external-identifiers/resolve")
    @Operation(summary = "Which record does this external id mean?")
    public Map<String, Object> resolve(@RequestParam String entityType, @RequestParam String sourceSystem, @RequestParam String externalId,
                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return externalIds.resolve(tenant, entityType, sourceSystem, externalId);
    }

    @DeleteMapping("/external-identifiers")
    @Operation(summary = "Remove a link to an external id")
    public ResponseEntity<Void> unlink(@RequestParam String entityType, @RequestParam String sourceSystem, @RequestParam String externalId,
                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        externalIds.unlink(tenant, entityType, sourceSystem, externalId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{collection}/{key}/external-identifiers")
    @Operation(summary = "External ids linked to a record")
    public List<ExternalIdService.Link> links(@PathVariable String collection, @PathVariable String key,
                                              @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return externalIds.list(tenant, handlers.byPath(collection), key);
    }
}
