package com.rollingstone.scm.platform.tenant;

import java.net.URI;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.data.domain.Sort;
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

import com.rollingstone.scm.platform.common.web.ETags;
import com.rollingstone.scm.platform.common.web.PageResponse;
import com.rollingstone.scm.platform.common.web.Paging;
import com.rollingstone.scm.platform.idempotency.IdempotencyService;
import com.rollingstone.scm.platform.tenant.TenantDtos.CreateTenantRequest;
import com.rollingstone.scm.platform.tenant.TenantDtos.TenantResponse;
import com.rollingstone.scm.platform.tenant.TenantDtos.UpdateTenantRequest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1/tenants")
@Tag(name = "Tenants", description = "Tenant registry (SaaS-001, SaaS-010)")
public class TenantController {

    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String REPLAYED = "Idempotent-Replayed";

    private final TenantService tenants;
    private final IdempotencyService idempotency;

    public TenantController(TenantService tenants, IdempotencyService idempotency) {
        this.tenants = tenants;
        this.idempotency = idempotency;
    }

    @GetMapping
    @Operation(summary = "Search tenants. Tenant users only ever see their own tenant.")
    public PageResponse<TenantResponse> search(@RequestParam(required = false) Tenant.Status status,
                                               @RequestParam(required = false) String q,
                                               @RequestParam(defaultValue = "0") int page,
                                               @RequestParam(defaultValue = "20") int size) {
        return PageResponse.of(tenants.search(status, q, Paging.of(page, size, Sort.by("tenantCode"))), TenantResponse::of);
    }

    @GetMapping("/stats")
    @Operation(summary = "Tenant count per status")
    public Map<Tenant.Status, Long> stats() {
        return tenants.countByStatus();
    }

    @GetMapping("/{tenantId}")
    @Operation(summary = "Get a tenant. The ETag header carries the version required by PUT's If-Match.")
    public ResponseEntity<TenantResponse> get(@PathVariable String tenantId) {
        Tenant tenant = tenants.get(tenantId);
        return ETags.ok(TenantResponse.of(tenant), tenant.getRowVersion());
    }

    @PostMapping
    @Operation(summary = "Register a tenant (status PENDING). Requires an Idempotency-Key header.")
    public ResponseEntity<TenantResponse> create(@RequestHeader(name = IDEMPOTENCY_KEY, required = false) String key,
                                                 @Valid @RequestBody CreateTenantRequest request) {
        IdempotencyService.Outcome outcome = idempotency.execute(IdempotencyService.PLATFORM_SCOPE, "tenant.create", key,
                request, 201, () -> tenants.create(request).getPublicId());
        Tenant tenant = tenants.get(outcome.reference());
        return ResponseEntity.created(URI.create("/api/v1/tenants/" + tenant.getPublicId()))
                .header(HttpHeaders.ETAG, ETags.of(tenant.getRowVersion()))
                .header(REPLAYED, String.valueOf(outcome.replayed()))
                .body(TenantResponse.of(tenant));
    }

    @PutMapping("/{tenantId}")
    @Operation(summary = "Update a tenant's profile. Requires If-Match.")
    public ResponseEntity<TenantResponse> update(@PathVariable String tenantId,
                                                 @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                 @Valid @RequestBody UpdateTenantRequest request) {
        long expected = ETags.requireVersion(ifMatch);
        Tenant tenant = tenants.update(tenantId, request, expected);
        return ETags.ok(TenantResponse.of(tenant), tenant.getRowVersion());
    }
}
