package com.rollingstone.scm.supplier.api;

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

import com.rollingstone.scm.supplier.catalog.HandlerRegistry;
import com.rollingstone.scm.supplier.functions.ExternalIdService;
import com.rollingstone.scm.supplier.functions.SupplierFunctions;
import com.rollingstone.scm.supplier.functions.ValidationService;
import com.rollingstone.scm.supplier.tenant.TenantContext;

/** Read models and functions on top of the records: supplier profile, sourcing options, prices, expiring certifications, validation, external ids. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Functions", description = "Supplier profile, sourcing options for an item, price for a quantity, expiring certifications, validation and external ids")
public class FunctionsController {

    private final SupplierFunctions functions;
    private final ValidationService validation;
    private final ExternalIdService externalIds;
    private final HandlerRegistry handlers;

    public FunctionsController(SupplierFunctions functions, ValidationService validation, ExternalIdService externalIds, HandlerRegistry handlers) {
        this.functions = functions;
        this.validation = validation;
        this.externalIds = externalIds;
        this.handlers = handlers;
    }

    @GetMapping("/suppliers/{code}/profile")
    @Operation(summary = "Everything about one supplier: sites, contacts, qualification, certifications, risk, contracts, payment terms, "
            + "bank details (masked), integrations, sourced items with lead times, lanes, capacity and prices; whether the tenant may order and pay today")
    public Map<String, Object> profile(@PathVariable String code, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.profile(tenant, code);
    }

    @GetMapping("/items/{itemCode}/sources")
    @Operation(summary = "Sourcing options for an item: which suppliers can deliver a quantity (in base units) to a facility on a day, "
            + "with order quantity, price break, lead time and free capacity; eligible and fastest first")
    public Map<String, Object> sources(@PathVariable String itemCode, @RequestParam(required = false) BigDecimal quantity,
                                       @RequestParam(required = false) String destination,
                                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate on,
                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.sources(tenant, itemCode, quantity, destination, on);
    }

    @GetMapping("/suppliers/{code}/items/{supplierSku}/price")
    @Operation(summary = "The contract price of a sourced item for a quantity (in purchase units) on a day: the quantity break that applies")
    public Map<String, Object> price(@PathVariable String code, @PathVariable String supplierSku, @RequestParam(required = false) BigDecimal quantity,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate on,
                                     @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.price(tenant, code, supplierSku, quantity, on);
    }

    @GetMapping("/supplier-certifications/expiring")
    @Operation(summary = "ACTIVE certifications that expire within the given number of days (default 90), soonest first")
    public List<Map<String, Object>> expiring(@RequestParam(defaultValue = "90") int days,
                                              @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.expiringCertifications(tenant, days);
    }

    @PostMapping("/validate")
    @Operation(summary = "Bulk check that codes exist and are ACTIVE in the tenant (other services call this before storing supplier codes)")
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
