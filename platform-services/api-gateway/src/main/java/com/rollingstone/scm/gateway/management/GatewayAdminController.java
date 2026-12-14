package com.rollingstone.scm.gateway.management;

import java.net.URI;
import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.rollingstone.scm.gateway.common.security.Roles;
import com.rollingstone.scm.gateway.common.web.ETags;
import com.rollingstone.scm.gateway.idempotency.IdempotencyService;
import com.rollingstone.scm.gateway.management.ManagementDtos.*;

/** The gateway's management API. Edits change the working copy; only published revisions change traffic. */
@RestController
@RequestMapping("/gateway/api/v1")
public class GatewayAdminController {

    private final RevisionService revisions;
    private final WorkingCopyService workingCopy;
    private final UpstreamAdminService upstreams;
    private final RuntimeView runtime;
    private final IdempotencyService idempotency;

    public GatewayAdminController(RevisionService revisions, WorkingCopyService workingCopy, UpstreamAdminService upstreams,
                                  RuntimeView runtime, IdempotencyService idempotency) {
        this.revisions = revisions;
        this.workingCopy = workingCopy;
        this.upstreams = upstreams;
        this.runtime = runtime;
        this.idempotency = idempotency;
    }

    // ---------------- tenants and working copy ----------------

    @GetMapping("/tenants")
    @PreAuthorize(Roles.CAN_READ)
    @Tag(name = "Tenants")
    @Operation(summary = "Tenants known to the gateway, with live and latest revision (tenant-bound callers: own tenant only)")
    public List<TenantSummary> tenants() {
        return revisions.tenants();
    }

    @GetMapping("/tenants/{tenantId}")
    @PreAuthorize(Roles.CAN_READ)
    @Tag(name = "Tenants")
    @Operation(summary = "A tenant's editable working copy, and whether it differs from the live revision")
    public TenantDetail tenant(@PathVariable String tenantId) {
        return revisions.detail(tenantId);
    }

    @PostMapping("/tenants/{tenantId}/issuers")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Trust an issuer (identity provider) and audience for this tenant")
    public ResponseEntity<IdResponse> addIssuer(@PathVariable String tenantId, @Valid @RequestBody IssuerRequest req) {
        long id = workingCopy.addIssuer(tenantId, req);
        return ResponseEntity.created(URI.create("/gateway/api/v1/tenants/" + tenantId)).body(new IdResponse(id));
    }

    @PatchMapping("/tenants/{tenantId}/issuers/{issuerId}")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Enable or disable a trusted issuer")
    public ResponseEntity<Void> setIssuerEnabled(@PathVariable String tenantId, @PathVariable long issuerId,
                                                 @Valid @RequestBody EnabledRequest req) {
        workingCopy.setIssuerEnabled(tenantId, issuerId, req.enabled());
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/tenants/{tenantId}/rate-limit-policies/{code}")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Create or replace a rate limit policy (token bucket)")
    public ResponseEntity<Void> putPolicy(@PathVariable String tenantId, @PathVariable String code, @Valid @RequestBody PolicyRequest req) {
        return workingCopy.putPolicy(tenantId, code, req) ? ResponseEntity.status(HttpStatus.CREATED).build() : ResponseEntity.noContent().build();
    }

    @PutMapping("/tenants/{tenantId}/routes/{routeCode}")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Create or replace a route (If-Match: \"<rowVersion>\" optional, to detect concurrent edits)")
    public ResponseEntity<Void> putRoute(@PathVariable String tenantId, @PathVariable String routeCode,
                                         @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                         @Valid @RequestBody RouteRequest req) {
        Long expected = ETags.optionalVersion(ifMatch);
        return workingCopy.putRoute(tenantId, routeCode, req, expected) ? ResponseEntity.status(HttpStatus.CREATED).build()
                : ResponseEntity.noContent().build();
    }

    @DeleteMapping("/tenants/{tenantId}/routes/{routeCode}")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Delete a route and every consumer grant to it")
    public ResponseEntity<Void> deleteRoute(@PathVariable String tenantId, @PathVariable String routeCode) {
        workingCopy.deleteRoute(tenantId, routeCode);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/tenants/{tenantId}/consumers")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Register an OAuth client as an API consumer of this tenant")
    public ResponseEntity<IdResponse> addConsumer(@PathVariable String tenantId, @Valid @RequestBody ConsumerRequest req) {
        long id = workingCopy.addConsumer(tenantId, req);
        return ResponseEntity.created(URI.create("/gateway/api/v1/tenants/" + tenantId)).body(new IdResponse(id));
    }

    @PutMapping("/tenants/{tenantId}/consumers/{consumerId}")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Update or enable/disable an API consumer")
    public ResponseEntity<Void> updateConsumer(@PathVariable String tenantId, @PathVariable long consumerId,
                                               @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                               @Valid @RequestBody ConsumerUpdateRequest req) {
        workingCopy.updateConsumer(tenantId, consumerId, req, ETags.optionalVersion(ifMatch));
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/tenants/{tenantId}/consumers/{consumerId}/grants")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Replace the routes an API consumer may call (optionally until expiresAt)")
    public ResponseEntity<Void> replaceGrants(@PathVariable String tenantId, @PathVariable long consumerId,
                                              @Valid @RequestBody GrantsRequest req) {
        workingCopy.replaceGrants(tenantId, consumerId, req);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/tenants/{tenantId}/network-rules")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Add an IP allow/deny rule for the tenant or one consumer")
    public ResponseEntity<IdResponse> addNetworkRule(@PathVariable String tenantId, @Valid @RequestBody NetworkRuleRequest req) {
        long id = workingCopy.addNetworkRule(tenantId, req);
        return ResponseEntity.created(URI.create("/gateway/api/v1/tenants/" + tenantId)).body(new IdResponse(id));
    }

    @DeleteMapping("/tenants/{tenantId}/network-rules/{ruleId}")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Delete a network rule")
    public ResponseEntity<Void> deleteNetworkRule(@PathVariable String tenantId, @PathVariable long ruleId) {
        workingCopy.deleteNetworkRule(tenantId, ruleId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/tenants/{tenantId}/cors-policies")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Allow a browser origin to call this tenant's APIs")
    public ResponseEntity<IdResponse> addCors(@PathVariable String tenantId, @Valid @RequestBody CorsRequest req) {
        long id = workingCopy.addCors(tenantId, req);
        return ResponseEntity.created(URI.create("/gateway/api/v1/tenants/" + tenantId)).body(new IdResponse(id));
    }

    @DeleteMapping("/tenants/{tenantId}/cors-policies/{corsId}")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Working copy")
    @Operation(summary = "Remove an allowed browser origin")
    public ResponseEntity<Void> deleteCors(@PathVariable String tenantId, @PathVariable long corsId) {
        workingCopy.deleteCors(tenantId, corsId);
        return ResponseEntity.noContent().build();
    }

    // ---------------- revisions ----------------

    @GetMapping("/tenants/{tenantId}/revisions")
    @PreAuthorize(Roles.CAN_READ)
    @Tag(name = "Revisions")
    @Operation(summary = "Revision history, newest first")
    public List<RevisionView> revisions(@PathVariable String tenantId) {
        return revisions.revisions(tenantId);
    }

    @GetMapping("/tenants/{tenantId}/revisions/{revisionNo}")
    @PreAuthorize(Roles.CAN_READ)
    @Tag(name = "Revisions")
    @Operation(summary = "One revision including its complete configuration snapshot")
    public RevisionView revision(@PathVariable String tenantId, @PathVariable long revisionNo) {
        return revisions.revision(tenantId, revisionNo);
    }

    @PostMapping("/tenants/{tenantId}/revisions")
    @PreAuthorize(Roles.CAN_EDIT)
    @Tag(name = "Revisions")
    @Operation(summary = "Validate the working copy and freeze it as a DRAFT revision (Idempotency-Key required)")
    public ResponseEntity<RevisionView> propose(@PathVariable String tenantId,
                                                @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        var outcome = idempotency.execute(tenantId, "gateway.revision.propose", key, tenantId, 201,
                () -> String.valueOf(revisions.propose(tenantId)));
        long no = Long.parseLong(outcome.reference());
        return ResponseEntity.status(outcome.status())
                .location(URI.create("/gateway/api/v1/tenants/" + tenantId + "/revisions/" + no))
                .header("Idempotent-Replayed", String.valueOf(outcome.replayed()))
                .body(revisions.revision(tenantId, no));
    }

    @PostMapping("/tenants/{tenantId}/revisions/{revisionNo}/approve")
    @PreAuthorize(Roles.CAN_APPROVE)
    @Tag(name = "Revisions")
    @Operation(summary = "Approve a DRAFT revision (not your own)")
    public RevisionView approve(@PathVariable String tenantId, @PathVariable long revisionNo,
                                @Valid @RequestBody(required = false) DecisionRequest req) {
        revisions.approve(tenantId, revisionNo, req == null ? null : req.comment());
        return revisions.revision(tenantId, revisionNo);
    }

    @PostMapping("/tenants/{tenantId}/revisions/{revisionNo}/reject")
    @PreAuthorize(Roles.CAN_APPROVE)
    @Tag(name = "Revisions")
    @Operation(summary = "Reject a DRAFT revision (not your own)")
    public RevisionView reject(@PathVariable String tenantId, @PathVariable long revisionNo,
                               @Valid @RequestBody(required = false) DecisionRequest req) {
        revisions.reject(tenantId, revisionNo, req == null ? null : req.comment());
        return revisions.revision(tenantId, revisionNo);
    }

    @PostMapping("/tenants/{tenantId}/revisions/{revisionNo}/publish")
    @PreAuthorize(Roles.CAN_PUBLISH)
    @Tag(name = "Revisions")
    @Operation(summary = "Make an APPROVED revision live, or roll back to an earlier PUBLISHED one (Idempotency-Key required)")
    public ResponseEntity<RevisionView> publish(@PathVariable String tenantId, @PathVariable long revisionNo,
                                                @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        var outcome = idempotency.execute(tenantId, "gateway.revision.publish", key, revisionNo, 200, () -> {
            revisions.publish(tenantId, revisionNo);
            return String.valueOf(revisionNo);
        });
        revisions.refreshRuntime();
        return ResponseEntity.status(outcome.status()).header("Idempotent-Replayed", String.valueOf(outcome.replayed()))
                .body(revisions.revision(tenantId, revisionNo));
    }

    // ---------------- upstreams and runtime ----------------

    @GetMapping("/upstreams")
    @PreAuthorize(Roles.CAN_READ)
    @Tag(name = "Upstream services")
    @Operation(summary = "The backend services the gateway can route to")
    public List<UpstreamView> upstreams() {
        return upstreams.list();
    }

    @GetMapping("/upstreams/{code}")
    @PreAuthorize(Roles.CAN_READ)
    @Tag(name = "Upstream services")
    @Operation(summary = "One upstream service (ETag = row version)")
    public ResponseEntity<UpstreamView> upstream(@PathVariable String code) {
        UpstreamView v = upstreams.get(code);
        return ResponseEntity.ok().eTag(ETags.of(v.rowVersion())).body(v);
    }

    @PutMapping("/upstreams/{code}")
    @PreAuthorize(Roles.CAN_MANAGE_UPSTREAMS)
    @Tag(name = "Upstream services")
    @Operation(summary = "Register or change an upstream service (platform-admin; effective within seconds, audited)")
    public ResponseEntity<Void> putUpstream(@PathVariable String code,
                                            @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                            @Valid @RequestBody UpstreamRequest req) {
        boolean created = upstreams.put(code, req, ETags.optionalVersion(ifMatch));
        revisions.refreshRuntime();
        return created ? ResponseEntity.status(HttpStatus.CREATED).build() : ResponseEntity.noContent().build();
    }

    @GetMapping("/runtime")
    @PreAuthorize(Roles.CAN_READ)
    @Tag(name = "Runtime")
    @Operation(summary = "What this gateway instance enforces right now: live revisions, upstreams, circuit breakers")
    public RuntimeView.Runtime runtime() {
        return runtime.current();
    }

    public record IdResponse(long id) {
    }
}
