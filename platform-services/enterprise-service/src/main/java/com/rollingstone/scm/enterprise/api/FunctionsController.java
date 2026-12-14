package com.rollingstone.scm.enterprise.api;

import java.time.Clock;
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

import com.rollingstone.scm.enterprise.catalog.HandlerRegistry;
import com.rollingstone.scm.enterprise.functions.ExternalIdService;
import com.rollingstone.scm.enterprise.functions.StructureService;
import com.rollingstone.scm.enterprise.functions.ValidationService;
import com.rollingstone.scm.enterprise.tenant.TenantContext;

/** Read models and functions on top of the records: structure trees, facility profile, opening hours, search, validation, external ids. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Functions", description = "Enterprise structure, facility profile, open/closed, capability search, validation and external ids")
public class FunctionsController {

    private final StructureService structure;
    private final ValidationService validation;
    private final ExternalIdService externalIds;
    private final HandlerRegistry handlers;
    private final Clock clock;

    public FunctionsController(StructureService structure, ValidationService validation, ExternalIdService externalIds,
                               HandlerRegistry handlers, Clock clock) {
        this.structure = structure;
        this.validation = validation;
        this.externalIds = externalIds;
        this.handlers = handlers;
        this.clock = clock;
    }

    @GetMapping("/enterprises/{code}/structure")
    @Operation(summary = "The enterprise as a tree: legal entities, organizations (with business units, cost centers, facilities), networks")
    public Map<String, Object> structure(@PathVariable String code, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return structure.structure(tenant, code);
    }

    @GetMapping("/facilities/{code}/profile")
    @Operation(summary = "A facility with its addresses, contacts, hours, capabilities, relationships, networks and whether it is open now")
    public Map<String, Object> profile(@PathVariable String code, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return structure.facilityProfile(tenant, code, clock.instant());
    }

    @GetMapping("/facilities/{code}/open")
    @Operation(summary = "Is the facility open at this moment (default now)? Uses its ACTIVE operating hours in its own time zone")
    public StructureService.OpenStatus open(@PathVariable String code,
                                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at,
                                            @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return structure.isOpen(tenant, code, at == null ? clock.instant() : at);
    }

    @GetMapping("/facilities/with-capability")
    @Operation(summary = "ACTIVE facilities that have a capability switched on, optionally inside a region (sub-regions included)")
    public List<StructureService.CapableFacility> withCapability(@RequestParam String capability, @RequestParam(required = false) String region,
                                                                 @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return structure.withCapability(tenant, capability, region);
    }

    @GetMapping("/distribution-networks/{code}/graph")
    @Operation(summary = "Members of a network with their roles, and the facility relationships between members")
    public Map<String, Object> network(@PathVariable String code, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return structure.network(tenant, code);
    }

    @PostMapping("/validate")
    @Operation(summary = "Bulk check that codes exist and are ACTIVE in the tenant (other services call this before storing facility_ref etc.)")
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
