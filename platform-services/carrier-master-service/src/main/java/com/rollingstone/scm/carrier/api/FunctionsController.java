package com.rollingstone.scm.carrier.api;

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

import com.rollingstone.scm.carrier.catalog.HandlerRegistry;
import com.rollingstone.scm.carrier.functions.ExternalIdService;
import com.rollingstone.scm.carrier.functions.CarrierFunctions;
import com.rollingstone.scm.carrier.functions.ValidationService;
import com.rollingstone.scm.carrier.tenant.TenantContext;

/** Read models and functions on top of the records: carrier profile and readiness, zone lookup, shipping options, expiring compliance, qualification, validation, external ids. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Functions", description = "Carrier profile and readiness, zone lookup, shipping options (rate shopping), expiring compliance, qualification overview, validation and external ids")
public class FunctionsController {

    private final CarrierFunctions functions;
    private final ValidationService validation;
    private final ExternalIdService externalIds;
    private final HandlerRegistry handlers;

    public FunctionsController(CarrierFunctions functions, ValidationService validation, ExternalIdService externalIds, HandlerRegistry handlers) {
        this.functions = functions;
        this.validation = validation;
        this.externalIds = externalIds;
        this.handlers = handlers;
    }

    @GetMapping("/carriers/{code}/profile")
    @Operation(summary = "Everything about one carrier: sites, contacts, fleet, integrations, services with limits, lanes with rate cards, "
            + "contracts with rates and fuel schedules, insurance, compliance documents, qualification gaps and readiness today")
    public Map<String, Object> profile(@PathVariable String code, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.profile(tenant, code);
    }

    @GetMapping("/carriers/{code}/readiness")
    @Operation(summary = "Whether freight may be tendered to the carrier on a day (default today): blockers, warnings and its priced lanes")
    public Map<String, Object> readiness(@PathVariable String code,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate on,
                                         @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.readiness(tenant, code, on);
    }

    @GetMapping("/carrier-qualification")
    @Operation(summary = "Every carrier with its qualification status and what keeps it from being tenderable today")
    public List<Map<String, Object>> qualification(@RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.qualificationOverview(tenant);
    }

    @GetMapping("/transport-zones/resolve")
    @Operation(summary = "The transport zone of a postal code: the ACTIVE zone of the country with the longest matching prefix")
    public Map<String, Object> resolveZone(@RequestParam String country, @RequestParam String postalCode,
                                           @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.resolveZone(tenant, country, postalCode);
    }

    @GetMapping("/shipping-options")
    @Operation(summary = "Rate shopping: every carrier service on the lane between the two postal codes on the ship date, priced "
            + "(line haul, fuel surcharge, accessorials) with its delivery date; cheapest eligible first, ineligible ones with reasons. "
            + "from and to are COUNTRY:POSTALCODE; from may also be FACILITY:CODE, a facility of ours")
    public Map<String, Object> shippingOptions(@RequestParam String from, @RequestParam String to,
                                               @RequestParam(required = false) BigDecimal weightKg,
                                               @RequestParam(required = false) Integer pallets,
                                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate shipDate,
                                               @RequestParam(defaultValue = "false") boolean hazmat,
                                               @RequestParam(defaultValue = "false") boolean coldChain,
                                               @RequestParam(required = false) BigDecimal lengthCm,
                                               @RequestParam(required = false) BigDecimal girthCm,
                                               @RequestParam(required = false) BigDecimal fuelIndex,
                                               @RequestParam(required = false) List<String> accessorials,
                                               @RequestParam(required = false) String carrier,
                                               @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.shippingOptions(tenant, new CarrierFunctions.Shipment(from, to, weightKg, pallets, shipDate, hazmat, coldChain,
                lengthCm, girthCm, fuelIndex, accessorials, carrier));
    }

    @GetMapping("/carrier-compliance/expiring")
    @Operation(summary = "ACTIVE insurance policies and compliance documents ending within the given days (default 30), expired ones included, soonest first")
    public List<Map<String, Object>> expiring(@RequestParam(defaultValue = "30") int days,
                                              @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.expiring(tenant, days);
    }

    @PostMapping("/validate")
    @Operation(summary = "Bulk check that codes exist and are ACTIVE in the tenant (other services call this before storing carrier codes, or CARRIER/SERVICE for a carrier service)")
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
