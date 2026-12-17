package com.rollingstone.scm.warehouse.api;

import java.math.BigDecimal;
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

import com.rollingstone.scm.warehouse.catalog.HandlerRegistry;
import com.rollingstone.scm.warehouse.functions.ExternalIdService;
import com.rollingstone.scm.warehouse.functions.WarehouseFunctions;
import com.rollingstone.scm.warehouse.functions.ValidationService;
import com.rollingstone.scm.warehouse.tenant.TenantContext;

/** Read models and functions on top of the records: warehouse layout, location by barcode, putaway candidates, strategies in force, pick routes, validation, external ids. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Functions", description = "Warehouse layout, location by barcode, putaway candidates, strategies in force, pick routes, validation and external ids")
public class FunctionsController {

    private final WarehouseFunctions functions;
    private final ValidationService validation;
    private final ExternalIdService externalIds;
    private final HandlerRegistry handlers;

    public FunctionsController(WarehouseFunctions functions, ValidationService validation, ExternalIdService externalIds, HandlerRegistry handlers) {
        this.functions = functions;
        this.validation = validation;
        this.externalIds = externalIds;
        this.handlers = handlers;
    }

    @GetMapping("/warehouses/{code}/layout")
    @Operation(summary = "A warehouse's whole picture: zones with aisles, racks, location counts by state and type and capacity totals; dock doors, "
            + "yard, equipment, work areas with zones and packing stations, pick paths, strategies in force, wave templates and printing label revisions")
    public Map<String, Object> layout(@PathVariable String code, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.layout(tenant, code);
    }

    @GetMapping("/locations/by-barcode/{barcode}")
    @Operation(summary = "What a scanner gets for a location label: address, type flags (pickable, reservable, mixing), capacity, temperature "
            + "and whether the location can be used now (ACTIVE and OPEN)")
    public Map<String, Object> byBarcode(@PathVariable String barcode, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.locationByBarcode(tenant, barcode);
    }

    @GetMapping("/warehouses/{code}/putaway-candidates")
    @Operation(summary = "Where goods may be put away: usable locations of reservable types that the handling class may use, in zones with the "
            + "temperature profile asked for and with room for the weight, volume and pallets; forward pick first. Also says why others were skipped")
    public Map<String, Object> putaway(@PathVariable String code, @RequestParam(required = false) String handlingClass,
                                       @RequestParam(required = false) String temperatureProfile, @RequestParam(required = false) BigDecimal weightKg,
                                       @RequestParam(required = false) BigDecimal volumeM3, @RequestParam(required = false) Integer pallets,
                                       @RequestParam(defaultValue = "50") int limit,
                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.putawayCandidates(tenant, code, handlingClass, temperatureProfile, weightKg, volumeM3, pallets, limit);
    }

    @GetMapping("/warehouses/{code}/strategies/effective")
    @Operation(summary = "The ACTIVE strategies of a type (PUTAWAY, ALLOCATION, PICKING, REPLENISHMENT) in force at an instant (default now), by priority")
    public Map<String, Object> effective(@PathVariable String code, @RequestParam String type,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at,
                                         @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.effectiveStrategies(tenant, code, type, at);
    }

    @GetMapping("/warehouses/{code}/pick-paths/{pathCode}/route")
    @Operation(summary = "A pick path's ACTIVE stops in order, with whether each can be visited now (location ACTIVE and OPEN)")
    public Map<String, Object> route(@PathVariable String code, @PathVariable String pathCode,
                                     @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.route(tenant, code, pathCode);
    }

    @PostMapping("/validate")
    @Operation(summary = "Bulk check that codes exist and are ACTIVE in the tenant (other services call this before storing warehouse codes)")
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
