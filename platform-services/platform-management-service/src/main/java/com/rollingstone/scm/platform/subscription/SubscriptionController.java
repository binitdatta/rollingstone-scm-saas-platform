package com.rollingstone.scm.platform.subscription;

import java.net.URI;
import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.platform.common.web.ETags;
import com.rollingstone.scm.platform.subscription.SubscriptionDtos.EntitlementRequest;
import com.rollingstone.scm.platform.subscription.SubscriptionDtos.EntitlementResponse;
import com.rollingstone.scm.platform.subscription.SubscriptionDtos.SubscriptionRequest;
import com.rollingstone.scm.platform.subscription.SubscriptionDtos.SubscriptionResponse;

import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1/tenants/{tenantId}")
@Tag(name = "Subscriptions & entitlements")
public class SubscriptionController {

    private final SubscriptionService subscriptions;

    public SubscriptionController(SubscriptionService subscriptions) {
        this.subscriptions = subscriptions;
    }

    @GetMapping("/subscriptions")
    public List<SubscriptionResponse> list(@PathVariable String tenantId) {
        return subscriptions.listSubscriptions(tenantId);
    }

    @GetMapping("/subscriptions/{subscriptionId}")
    public ResponseEntity<SubscriptionResponse> get(@PathVariable String tenantId, @PathVariable long subscriptionId) {
        SubscriptionResponse s = subscriptions.getSubscription(tenantId, subscriptionId);
        return ETags.ok(s, s.version());
    }

    @PostMapping("/subscriptions")
    public ResponseEntity<SubscriptionResponse> create(@PathVariable String tenantId, @Valid @RequestBody SubscriptionRequest request) {
        SubscriptionResponse s = subscriptions.createSubscription(tenantId, request);
        return ResponseEntity.created(URI.create("/api/v1/tenants/" + tenantId + "/subscriptions/" + s.subscriptionId()))
                .header(HttpHeaders.ETAG, ETags.of(s.version())).body(s);
    }

    @PutMapping("/subscriptions/{subscriptionId}")
    public ResponseEntity<SubscriptionResponse> update(@PathVariable String tenantId, @PathVariable long subscriptionId,
                                                       @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                       @Valid @RequestBody SubscriptionRequest request) {
        long expected = ETags.requireVersion(ifMatch);
        SubscriptionResponse s = subscriptions.updateSubscription(tenantId, subscriptionId, request, expected);
        return ETags.ok(s, s.version());
    }

    @GetMapping("/entitlements")
    public List<EntitlementResponse> entitlements(@PathVariable String tenantId) {
        return subscriptions.listEntitlements(tenantId);
    }

    @GetMapping("/entitlements/{moduleCode}")
    public ResponseEntity<EntitlementResponse> entitlement(@PathVariable String tenantId, @PathVariable String moduleCode) {
        EntitlementResponse e = subscriptions.getEntitlement(tenantId, moduleCode);
        return ETags.ok(e, e.version());
    }

    /** Create (201, no If-Match) or change (200, If-Match required) the tenant's entitlement to one module. */
    @PutMapping("/entitlements/{moduleCode}")
    public ResponseEntity<EntitlementResponse> putEntitlement(@PathVariable String tenantId, @PathVariable String moduleCode,
                                                              @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
                                                              @Valid @RequestBody EntitlementRequest request) {
        var result = subscriptions.putEntitlement(tenantId, moduleCode, request, ETags.optionalVersion(ifMatch));
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .header(HttpHeaders.ETAG, ETags.of(result.body().version())).body(result.body());
    }
}
