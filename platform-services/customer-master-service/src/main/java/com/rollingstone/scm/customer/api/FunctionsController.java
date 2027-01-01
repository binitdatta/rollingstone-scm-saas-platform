package com.rollingstone.scm.customer.api;

import java.time.Instant;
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

import com.rollingstone.scm.customer.catalog.HandlerRegistry;
import com.rollingstone.scm.customer.functions.ExternalIdService;
import com.rollingstone.scm.customer.functions.CustomerFunctions;
import com.rollingstone.scm.customer.functions.ValidationService;
import com.rollingstone.scm.customer.tenant.TenantContext;

/** Read models and functions on top of the records: customer profile, order readiness, delivery promise, item codes, consent, privacy requests due, validation, external ids. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Functions", description = "Customer profile, order readiness, delivery promise, customer item codes, consent, privacy requests due, validation and external ids")
public class FunctionsController {

    private final CustomerFunctions functions;
    private final ValidationService validation;
    private final ExternalIdService externalIds;
    private final HandlerRegistry handlers;

    public FunctionsController(CustomerFunctions functions, ValidationService validation, ExternalIdService externalIds, HandlerRegistry handlers) {
        this.functions = functions;
        this.validation = validation;
        this.externalIds = externalIds;
        this.handlers = handlers;
    }

    @GetMapping("/customers/{code}/profile")
    @Operation(summary = "Everything about one customer: addresses, contacts, channel ids, documents, hierarchy, current consents, "
            + "privacy requests, and each account with its ship-to/bill-to, delivery windows, service, shipping, tax and return terms, "
            + "credit reviews, holds, customer item codes and whether it can order now")
    public Map<String, Object> profile(@PathVariable String code, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.profile(tenant, code);
    }

    @GetMapping("/customer-accounts/by-number/{accountNumber}/order-readiness")
    @Operation(summary = "Whether the account may place an order now (to the given ship-to, or its default one): blockers (customer blocked, "
            + "holds, credit not approved, no ship-to) and warnings (no tax or service profile), with credit, ship-to, bill-to and terms in force")
    public Map<String, Object> orderReadiness(@PathVariable String accountNumber, @RequestParam(required = false) String shipTo,
                                              @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.orderReadiness(tenant, accountNumber, shipTo);
    }

    @GetMapping("/customer-accounts/by-number/{accountNumber}/return-terms")
    @Operation(summary = "The return terms agreed with the account that are in force today (used by returns in order-management); policyCode is null when nothing is agreed")
    public Map<String, Object> returnTerms(@PathVariable String accountNumber, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.returnTerms(tenant, accountNumber);
    }

    @GetMapping("/customer-accounts/by-number/{accountNumber}/delivery-promise")
    @Operation(summary = "When an order placed at 'from' (default now) arrives at a ship-to: the service profile's delivery days in working "
            + "days, then the first delivery window, in the ship-to's time zone and in UTC")
    public Map<String, Object> deliveryPromise(@PathVariable String accountNumber, @RequestParam(required = false) String shipTo,
                                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                               @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.deliveryPromise(tenant, accountNumber, shipTo, from);
    }

    @GetMapping("/customer-accounts/by-number/{accountNumber}/items/{customerItemCode}")
    @Operation(summary = "Which of our items the customer's own item code means on this account (ACTIVE references only), and the unit they order in")
    public Map<String, Object> item(@PathVariable String accountNumber, @PathVariable String customerItemCode,
                                    @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.item(tenant, accountNumber, customerItemCode);
    }

    @GetMapping("/customers/{code}/consents/{purpose}")
    @Operation(summary = "Whether the customer consents to a purpose now: the latest ACTIVE decision (GRANTED, WITHDRAWN, or NONE when never asked)")
    public Map<String, Object> consent(@PathVariable String code, @PathVariable String purpose,
                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.consent(tenant, code, purpose);
    }

    @GetMapping("/customer-privacy-requests/due")
    @Operation(summary = "OPEN and REVIEW privacy requests due within the given number of days (default 7), overdue ones included, soonest first")
    public List<Map<String, Object>> privacyDue(@RequestParam(defaultValue = "7") int days,
                                                @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.privacyDue(tenant, days);
    }

    @PostMapping("/validate")
    @Operation(summary = "Bulk check that codes exist and are ACTIVE in the tenant (other services call this before storing customer codes or account numbers)")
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
