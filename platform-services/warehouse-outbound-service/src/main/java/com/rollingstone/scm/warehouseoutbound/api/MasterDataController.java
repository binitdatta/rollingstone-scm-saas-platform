package com.rollingstone.scm.warehouseoutbound.api;

import java.net.URI;
import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpHeaders;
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

import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.warehouseoutbound.catalog.HandlerRegistry;
import com.rollingstone.scm.warehouseoutbound.catalog.MasterType;
import com.rollingstone.scm.warehouseoutbound.change.MasterDataService;
import com.rollingstone.scm.warehouseoutbound.common.web.ETags;
import com.rollingstone.scm.warehouseoutbound.common.web.PageResponse;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantContext;

/**
 * One uniform REST contract for every master data type; {collection} is one of the paths in GET /api/v1/catalog
 * (countries, currencies, units-of-measure, exchange-rates ...). Coded types are addressed by code, others by id.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Purchasing setup", description = "List, read, create, edit and govern any master data type")
public class MasterDataController {

    /** Optional body of life-cycle actions. A reject needs a comment. */
    public record CommentRequest(@Size(max = 1000) String comment) {
    }

    private final MasterDataService service;
    private final HandlerRegistry handlers;

    public MasterDataController(MasterDataService service, HandlerRegistry handlers) {
        this.service = service;
        this.handlers = handlers;
    }

    @GetMapping("/{collection}")
    @Operation(summary = "List records of a type", description = "Filter by status (ACTIVE, INACTIVE, DRAFT, ARCHIVED) and q "
            + "(contains, on code and name; for exchange-rates a currency code). Pages of at most 100.")
    public PageResponse<Map<String, Object>> list(@PathVariable String collection,
                                                  @RequestParam(required = false) String status,
                                                  @RequestParam(required = false) String q,
                                                  @RequestParam(defaultValue = "0") int page,
                                                  @RequestParam(defaultValue = "25") int size,
                                                  @Parameter(description = "Platform users: tenant to read; default the platform template")
                                                  @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return service.list(handlers.byPath(collection), tenant, status, q, page, size);
    }

    @GetMapping("/{collection}/{key}")
    @Operation(summary = "Read one record; the ETag is its version, needed for every change")
    public ResponseEntity<Map<String, Object>> get(@PathVariable String collection, @PathVariable String key,
                                                   @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        Map<String, Object> view = service.get(handlers.byPath(collection), tenant, key);
        return ETags.ok(view, (Long) view.get("version"));
    }

    @PostMapping("/{collection}")
    @Operation(summary = "Create a record (DRAFT; consents are recorded ACTIVE). Requires Idempotency-Key")
    public ResponseEntity<Map<String, Object>> create(@PathVariable String collection, @RequestBody JsonNode body,
                                                      @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                                      @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        MasterType type = handlers.byPath(collection);
        MasterDataService.Created created = service.create(type, tenant, body, idempotencyKey);
        Map<String, Object> view = created.view();
        return ResponseEntity.created(URI.create("/api/v1/" + type.path() + "/" + view.get("key")))
                .header(HttpHeaders.ETAG, ETags.of((Long) view.get("version")))
                .header("Idempotent-Replayed", String.valueOf(created.replayed()))
                .body(view);
    }

    @PutMapping("/{collection}/{key}")
    @Operation(summary = "Change a record's content (If-Match required). Fields other services rely on are locked while ACTIVE")
    public ResponseEntity<Map<String, Object>> update(@PathVariable String collection, @PathVariable String key, @RequestBody JsonNode body,
                                                      @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                      @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        Map<String, Object> view = service.update(handlers.byPath(collection), tenant, key, ETags.optionalVersion(ifMatch), body);
        return ETags.ok(view, (Long) view.get("version"));
    }

    @PostMapping("/{collection}/{key}/{action:approve|reject|deactivate|reactivate|archive}")
    @Operation(summary = "Life cycle: approve / reject (approver, not the last editor), deactivate / archive (steward), "
            + "reactivate (approver). If-Match required")
    public ResponseEntity<Map<String, Object>> transition(@PathVariable String collection, @PathVariable String key,
                                                          @PathVariable String action,
                                                          @RequestBody(required = false) CommentRequest body,
                                                          @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                          @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        Map<String, Object> view = service.transition(handlers.byPath(collection), tenant, key, ETags.optionalVersion(ifMatch),
                MasterDataService.parseAction(action), body == null ? null : body.comment());
        return ETags.ok(view, (Long) view.get("version"));
    }

    @GetMapping("/{collection}/{key}/history")
    @Operation(summary = "Who changed what and when (business_audit), newest first")
    public List<MasterDataService.HistoryEntry> history(@PathVariable String collection, @PathVariable String key,
                                                       @RequestHeader(value = TenantContext.HEADER, required = false) String tenant) {
        return service.history(handlers.byPath(collection), tenant, key);
    }
}
