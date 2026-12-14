package com.rollingstone.scm.item.api;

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

import com.rollingstone.scm.item.catalog.HandlerRegistry;
import com.rollingstone.scm.item.functions.ExternalIdService;
import com.rollingstone.scm.item.functions.ItemFunctions;
import com.rollingstone.scm.item.functions.ValidationService;
import com.rollingstone.scm.item.tenant.TenantContext;

/** Read models and functions on top of the records: item profile, barcode scan, conversions, kits, effective-dated lookups, validation, external ids. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Functions", description = "Item profile, barcode scan, unit conversion, kit explosion, substitutes, assortment and tariff on a day, category tree, validation and external ids")
public class FunctionsController {

    private final ItemFunctions functions;
    private final ValidationService validation;
    private final ExternalIdService externalIds;
    private final HandlerRegistry handlers;

    public FunctionsController(ItemFunctions functions, ValidationService validation, ExternalIdService externalIds, HandlerRegistry handlers) {
        this.functions = functions;
        this.validation = validation;
        this.externalIds = externalIds;
        this.handlers = handlers;
    }

    @GetMapping("/items/{code}/profile")
    @Operation(summary = "Everything about one SKU: product, category path, packaging ladder with barcodes, attributes, substitutes, kit, facility settings, documents, tariffs, and what it still needs to become ACTIVE")
    public Map<String, Object> profile(@PathVariable String code, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.profile(tenant, code);
    }

    @GetMapping("/barcodes/{barcode}")
    @Operation(summary = "Scan: which item and package a barcode is, how many base units, and whether it may be used (all ACTIVE)")
    public ItemFunctions.ScanResult scan(@PathVariable String barcode, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.scan(tenant, barcode);
    }

    @GetMapping("/items/{code}/convert")
    @Operation(summary = "Convert a quantity between packaging levels (package code, level or base unit): 100 EA = 8 CS12 + 4 EA")
    public ItemFunctions.Conversion convert(@PathVariable String code, @RequestParam BigDecimal quantity, @RequestParam String from,
                                            @RequestParam String to, @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.convert(tenant, code, quantity, from, to);
    }

    @GetMapping("/items/{code}/kit")
    @Operation(summary = "Explode a kit into its ACTIVE components, sub-kits included, for a number of kits; with leaf totals")
    public Map<String, Object> kit(@PathVariable String code, @RequestParam(required = false) BigDecimal quantity,
                                   @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.explode(tenant, code, quantity);
    }

    @GetMapping("/items/{code}/substitutes")
    @Operation(summary = "ACTIVE substitutes in priority order, with the quantity needed to replace the given quantity")
    public List<Map<String, Object>> substitutes(@PathVariable String code, @RequestParam(required = false) BigDecimal quantity,
                                                 @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.substitutes(tenant, code, quantity);
    }

    @GetMapping("/items/{code}/tariff")
    @Operation(summary = "The tariff (HS) code that applies to the item in a country on a day (default today)")
    public Map<String, Object> tariff(@PathVariable String code, @RequestParam String country,
                                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate on,
                                      @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.tariff(tenant, code, country, on);
    }

    @GetMapping("/assortments/{code}/items")
    @Operation(summary = "The items an assortment lists on a day (default today)")
    public Map<String, Object> assortment(@PathVariable String code,
                                          @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate on,
                                          @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.assortmentOn(tenant, code, on);
    }

    @GetMapping("/merchandise-categories/tree")
    @Operation(summary = "The merchandise hierarchy as a tree with product counts")
    public Map<String, Object> tree(@RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.categoryTree(tenant);
    }

    @GetMapping("/item-documents/expiring")
    @Operation(summary = "ACTIVE documents that expire within the given number of days (default 30), soonest first")
    public List<Map<String, Object>> expiring(@RequestParam(defaultValue = "30") int days,
                                              @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return functions.expiringDocuments(tenant, days);
    }

    @PostMapping("/validate")
    @Operation(summary = "Bulk check that codes exist and are ACTIVE in the tenant (other services call this before storing item codes)")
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
