package com.rollingstone.scm.gateway.ui;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import tools.jackson.core.type.TypeReference;

import com.rollingstone.scm.gateway.common.error.ApiException;
import com.rollingstone.scm.gateway.common.json.JsonSupport;
import com.rollingstone.scm.gateway.common.security.CurrentActor;
import com.rollingstone.scm.gateway.common.security.MeController;
import com.rollingstone.scm.gateway.common.security.Roles;
import com.rollingstone.scm.gateway.idempotency.IdempotencyService;
import com.rollingstone.scm.gateway.management.ManagementDtos.*;
import com.rollingstone.scm.gateway.management.RevisionService;
import com.rollingstone.scm.gateway.management.RuntimeView;
import com.rollingstone.scm.gateway.management.UpstreamAdminService;
import com.rollingstone.scm.gateway.management.WorkingCopyService;
import com.rollingstone.scm.gateway.model.ApiConsumer;
import com.rollingstone.scm.gateway.model.GatewayRoute;
import com.rollingstone.scm.gateway.model.NetworkAccessRule;
import com.rollingstone.scm.gateway.model.RateLimitPolicy;
import com.rollingstone.scm.gateway.runtime.InvalidGatewayConfigException;
import com.rollingstone.scm.gateway.ui.UiSupport.Flash;

/** Thymeleaf UI. Every action goes through the same services, role checks and audit events as the REST API. */
@Controller
public class GatewayUiController {

    private final RevisionService revisions;
    private final WorkingCopyService workingCopy;
    private final UpstreamAdminService upstreams;
    private final RuntimeView runtime;
    private final IdempotencyService idempotency;
    private final MeController me;
    private final CurrentActor currentActor;
    private final JsonSupport json;
    private final Validator validator;

    public GatewayUiController(RevisionService revisions, WorkingCopyService workingCopy, UpstreamAdminService upstreams,
                               RuntimeView runtime, IdempotencyService idempotency, MeController me, CurrentActor currentActor,
                               JsonSupport json, Validator validator) {
        this.revisions = revisions;
        this.workingCopy = workingCopy;
        this.upstreams = upstreams;
        this.runtime = runtime;
        this.idempotency = idempotency;
        this.me = me;
        this.currentActor = currentActor;
        this.json = json;
        this.validator = validator;
    }

    @GetMapping("/")
    public String index() {
        return "index";
    }

    // ------------------------------------------------------------------ dashboard

    @GetMapping("/ui/dashboard")
    @PreAuthorize(Roles.CAN_READ)
    public String dashboard(Model model) {
        model.addAttribute("tenants", revisions.tenants());
        model.addAttribute("runtime", runtime.current());
        return "ui/dashboard";
    }

    // ------------------------------------------------------------------ tenant working copy

    @GetMapping("/ui/tenants/{tenantId}")
    @PreAuthorize(Roles.CAN_READ)
    public String tenant(@PathVariable String tenantId, Model model) {
        TenantDetail d = revisions.detail(tenantId);
        model.addAttribute("d", d);
        model.addAttribute("revisions", revisions.revisions(tenantId));
        model.addAttribute("upstreams", upstreams.list());
        model.addAttribute("formKey", UUID.randomUUID().toString());
        model.addAttribute("caps", MeController.capabilities(currentActor.get()));
        model.addAttribute("keyStrategies", RateLimitPolicy.KeyStrategy.values());
        model.addAttribute("consumerTypes", ApiConsumer.Type.values());
        model.addAttribute("ruleActions", NetworkAccessRule.Action.values());
        return "ui/tenant";
    }

    @PostMapping("/ui/tenants/{tenantId}/issuers")
    @PreAuthorize(Roles.CAN_EDIT)
    public String addIssuer(@PathVariable String tenantId, @RequestParam String issuerUri, @RequestParam String audience,
                            RedirectAttributes redirect) {
        IssuerRequest req = new IssuerRequest(issuerUri.trim(), audience.trim());
        return command(redirect, tenantUrl(tenantId), req, () -> "Issuer " + workingCopy.addIssuer(tenantId, req) + " added to the working copy");
    }

    @PostMapping("/ui/tenants/{tenantId}/issuers/{issuerId}/state")
    @PreAuthorize(Roles.CAN_EDIT)
    public String issuerState(@PathVariable String tenantId, @PathVariable long issuerId, @RequestParam boolean enabled,
                              RedirectAttributes redirect) {
        return command(redirect, tenantUrl(tenantId), null, () -> {
            workingCopy.setIssuerEnabled(tenantId, issuerId, enabled);
            return "Issuer " + issuerId + (enabled ? " enabled" : " disabled") + " in the working copy";
        });
    }

    @PostMapping("/ui/tenants/{tenantId}/rate-limit-policies")
    @PreAuthorize(Roles.CAN_EDIT)
    public String putPolicy(@PathVariable String tenantId, @RequestParam String code, @RequestParam RateLimitPolicy.KeyStrategy keyStrategy,
                            @RequestParam Integer requestsPerSecond, @RequestParam Integer burstCapacity,
                            @RequestParam(defaultValue = "false") boolean enabled, RedirectAttributes redirect) {
        PolicyRequest req = new PolicyRequest(keyStrategy, requestsPerSecond, burstCapacity, enabled);
        return command(redirect, tenantUrl(tenantId), req, () -> (workingCopy.putPolicy(tenantId, code.trim(), req) ? "Created" : "Updated")
                + " rate limit policy " + code.trim().toUpperCase());
    }

    @GetMapping("/ui/tenants/{tenantId}/routes/{routeCode}")
    @PreAuthorize(Roles.CAN_READ)
    public String routeForm(@PathVariable String tenantId, @PathVariable String routeCode, Model model) {
        TenantDetail d = revisions.detail(tenantId);
        RouteView route = "new".equals(routeCode) ? null
                : d.routes().stream().filter(r -> r.code().equals(routeCode)).findFirst()
                .orElseThrow(() -> new ApiException.NotFound("Route", routeCode));
        model.addAttribute("d", d);
        model.addAttribute("route", route);
        model.addAttribute("filtersJson", route == null ? "[]" : json.mapper().writerWithDefaultPrettyPrinter()
                .writeValueAsString(route.filters().stream().map(f -> Map.of("type", f.type().name(), "config", f.config())).toList()));
        model.addAttribute("upstreams", upstreams.list());
        model.addAttribute("methods", GatewayRoute.Method.values());
        model.addAttribute("authModes", GatewayRoute.AuthMode.values());
        model.addAttribute("caps", MeController.capabilities(currentActor.get()));
        return "ui/route";
    }

    @PostMapping("/ui/tenants/{tenantId}/routes")
    @PreAuthorize(Roles.CAN_EDIT)
    public String putRoute(@PathVariable String tenantId, @RequestParam String routeCode, @RequestParam String serviceCode,
                           @RequestParam String pathPattern, @RequestParam(required = false) String hostPattern,
                           @RequestParam Integer order, @RequestParam GatewayRoute.AuthMode authMode,
                           @RequestParam(defaultValue = "false") boolean tokenRelay,
                           @RequestParam(required = false) String rateLimitPolicyCode,
                           @RequestParam(defaultValue = "false") boolean enabled,
                           @RequestParam(required = false) List<GatewayRoute.Method> methods,
                           @RequestParam(required = false) String requiredScopes,
                           @RequestParam(defaultValue = "[]") String filters,
                           @RequestParam(required = false) Long rowVersion, RedirectAttributes redirect) {
        String back = "/ui/tenants/" + tenantId + "/routes/" + (rowVersion == null ? "new" : routeCode);
        List<FilterRequest> filterList;
        try {
            filterList = json.mapper().readValue(filters.isBlank() ? "[]" : filters, new TypeReference<List<FilterRequest>>() { });
        } catch (RuntimeException e) {
            redirect.addFlashAttribute("flash", Flash.error("Filters must be a JSON array of {\"type\": ..., \"config\": {...}} [INVALID_JSON]"));
            return "redirect:" + back;
        }
        List<String> scopes = requiredScopes == null || requiredScopes.isBlank() ? List.of()
                : Arrays.stream(requiredScopes.trim().split("[\\s,]+")).toList();
        RouteRequest req = new RouteRequest(serviceCode, pathPattern.trim(), hostPattern, order, authMode, tokenRelay,
                rateLimitPolicyCode, enabled, methods == null ? List.of() : methods, scopes, filterList);
        String saved = command(redirect, tenantUrl(tenantId), req, () -> (workingCopy.putRoute(tenantId, routeCode.trim(), req, rowVersion)
                ? "Created" : "Updated") + " route " + routeCode.trim() + " in the working copy");
        return redirect.getFlashAttributes().get("flash") instanceof Flash f && "danger".equals(f.kind()) ? "redirect:" + back : saved;
    }

    @PostMapping("/ui/tenants/{tenantId}/routes/{routeCode}/delete")
    @PreAuthorize(Roles.CAN_EDIT)
    public String deleteRoute(@PathVariable String tenantId, @PathVariable String routeCode, RedirectAttributes redirect) {
        return command(redirect, tenantUrl(tenantId), null, () -> {
            workingCopy.deleteRoute(tenantId, routeCode);
            return "Route " + routeCode + " deleted from the working copy";
        });
    }

    @PostMapping("/ui/tenants/{tenantId}/consumers")
    @PreAuthorize(Roles.CAN_EDIT)
    public String addConsumer(@PathVariable String tenantId, @RequestParam Long issuerId, @RequestParam String clientId,
                              @RequestParam String name, @RequestParam ApiConsumer.Type type,
                              @RequestParam(required = false) String credentialSecretRef,
                              @RequestParam(defaultValue = "false") boolean enabled, RedirectAttributes redirect) {
        ConsumerRequest req = new ConsumerRequest(issuerId, clientId.trim(), name.trim(), type, credentialSecretRef, enabled);
        return command(redirect, tenantUrl(tenantId), req, () -> "Consumer " + req.clientId() + " registered (id "
                + workingCopy.addConsumer(tenantId, req) + ")");
    }

    @PostMapping("/ui/tenants/{tenantId}/consumers/{consumerId}/state")
    @PreAuthorize(Roles.CAN_EDIT)
    public String consumerState(@PathVariable String tenantId, @PathVariable long consumerId, @RequestParam String name,
                                @RequestParam ApiConsumer.Type type, @RequestParam(required = false) String credentialSecretRef,
                                @RequestParam boolean enabled, RedirectAttributes redirect) {
        ConsumerUpdateRequest req = new ConsumerUpdateRequest(name, type, credentialSecretRef, enabled);
        return command(redirect, tenantUrl(tenantId), req, () -> {
            workingCopy.updateConsumer(tenantId, consumerId, req, null);
            return "Consumer " + consumerId + (enabled ? " enabled" : " disabled") + " in the working copy";
        });
    }

    @PostMapping("/ui/tenants/{tenantId}/consumers/{consumerId}/grants")
    @PreAuthorize(Roles.CAN_EDIT)
    public String grants(@PathVariable String tenantId, @PathVariable long consumerId,
                         @RequestParam(required = false) List<String> routeCodes, RedirectAttributes redirect) {
        GrantsRequest req = new GrantsRequest((routeCodes == null ? List.<String>of() : routeCodes).stream()
                .map(c -> new GrantRequest(c, null)).toList());
        return command(redirect, tenantUrl(tenantId), req, () -> {
            workingCopy.replaceGrants(tenantId, consumerId, req);
            return "Consumer " + consumerId + " is now granted " + req.grants().size() + " route(s) in the working copy";
        });
    }

    @PostMapping("/ui/tenants/{tenantId}/network-rules")
    @PreAuthorize(Roles.CAN_EDIT)
    public String addRule(@PathVariable String tenantId, @RequestParam(required = false) Long consumerId, @RequestParam String cidr,
                          @RequestParam NetworkAccessRule.Action action, @RequestParam Integer priority, RedirectAttributes redirect) {
        NetworkRuleRequest req = new NetworkRuleRequest(consumerId, cidr, action, priority);
        return command(redirect, tenantUrl(tenantId), req, () -> "Network rule " + workingCopy.addNetworkRule(tenantId, req) + " added");
    }

    @PostMapping("/ui/tenants/{tenantId}/network-rules/{ruleId}/delete")
    @PreAuthorize(Roles.CAN_EDIT)
    public String deleteRule(@PathVariable String tenantId, @PathVariable long ruleId, RedirectAttributes redirect) {
        return command(redirect, tenantUrl(tenantId), null, () -> {
            workingCopy.deleteNetworkRule(tenantId, ruleId);
            return "Network rule " + ruleId + " deleted";
        });
    }

    @PostMapping("/ui/tenants/{tenantId}/cors-policies")
    @PreAuthorize(Roles.CAN_EDIT)
    public String addCors(@PathVariable String tenantId, @RequestParam String origin,
                          @RequestParam(required = false) List<GatewayRoute.Method> methods, @RequestParam(required = false) String headers,
                          @RequestParam(defaultValue = "false") boolean allowCredentials, @RequestParam Integer maxAgeSeconds,
                          RedirectAttributes redirect) {
        List<String> headerList = headers == null || headers.isBlank() ? List.of() : Arrays.stream(headers.trim().split("[\\s,]+")).toList();
        CorsRequest req = new CorsRequest(origin.trim(), methods == null ? List.of() : methods, headerList, allowCredentials, maxAgeSeconds);
        return command(redirect, tenantUrl(tenantId), req, () -> "Origin " + req.origin() + " added (id " + workingCopy.addCors(tenantId, req) + ")");
    }

    @PostMapping("/ui/tenants/{tenantId}/cors-policies/{corsId}/delete")
    @PreAuthorize(Roles.CAN_EDIT)
    public String deleteCors(@PathVariable String tenantId, @PathVariable long corsId, RedirectAttributes redirect) {
        return command(redirect, tenantUrl(tenantId), null, () -> {
            workingCopy.deleteCors(tenantId, corsId);
            return "CORS origin " + corsId + " removed";
        });
    }

    // ------------------------------------------------------------------ revisions

    @GetMapping("/ui/tenants/{tenantId}/revisions/{revisionNo}")
    @PreAuthorize(Roles.CAN_READ)
    public String revision(@PathVariable String tenantId, @PathVariable long revisionNo, Model model) {
        RevisionView r = revisions.revision(tenantId, revisionNo);
        model.addAttribute("tenant", revisions.detail(tenantId).tenant());
        model.addAttribute("r", r);
        model.addAttribute("snapshotJson", json.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(r.snapshot()));
        model.addAttribute("formKey", UUID.randomUUID().toString());
        model.addAttribute("caps", MeController.capabilities(currentActor.get()));
        return "ui/revision";
    }

    /** The hidden formKey makes a double-click (or a browser re-POST) create one revision, not two. */
    @PostMapping("/ui/tenants/{tenantId}/revisions")
    @PreAuthorize(Roles.CAN_EDIT)
    public String propose(@PathVariable String tenantId, @RequestParam String formKey, RedirectAttributes redirect) {
        try {
            var outcome = idempotency.execute(tenantId, "gateway.revision.propose", formKey, tenantId, 201,
                    () -> String.valueOf(revisions.propose(tenantId)));
            redirect.addFlashAttribute("flash", Flash.success("Revision " + outcome.reference()
                    + " proposed (DRAFT). A second person must approve it before it can be published."));
            return "redirect:/ui/tenants/" + tenantId + "/revisions/" + outcome.reference();
        } catch (InvalidGatewayConfigException e) {
            redirect.addFlashAttribute("flash", Flash.error(e.getMessage() + ": " + e.violations().stream()
                    .map(v -> v.field() + " - " + v.message()).collect(Collectors.joining("; ")) + " [INVALID_GATEWAY_CONFIG]"));
            return "redirect:" + tenantUrl(tenantId);
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, tenantUrl(tenantId));
        }
    }

    @PostMapping("/ui/tenants/{tenantId}/revisions/{revisionNo}/approve")
    @PreAuthorize(Roles.CAN_APPROVE)
    public String approve(@PathVariable String tenantId, @PathVariable long revisionNo, @RequestParam(required = false) String comment,
                          RedirectAttributes redirect) {
        return command(redirect, revisionUrl(tenantId, revisionNo), new DecisionRequest(comment), () -> {
            revisions.approve(tenantId, revisionNo, comment);
            return "Revision " + revisionNo + " approved. It can now be published.";
        });
    }

    @PostMapping("/ui/tenants/{tenantId}/revisions/{revisionNo}/reject")
    @PreAuthorize(Roles.CAN_APPROVE)
    public String reject(@PathVariable String tenantId, @PathVariable long revisionNo, @RequestParam(required = false) String comment,
                         RedirectAttributes redirect) {
        return command(redirect, revisionUrl(tenantId, revisionNo), new DecisionRequest(comment), () -> {
            revisions.reject(tenantId, revisionNo, comment);
            return "Revision " + revisionNo + " rejected.";
        });
    }

    @PostMapping("/ui/tenants/{tenantId}/revisions/{revisionNo}/publish")
    @PreAuthorize(Roles.CAN_PUBLISH)
    public String publish(@PathVariable String tenantId, @PathVariable long revisionNo, @RequestParam String formKey,
                          RedirectAttributes redirect) {
        String result = command(redirect, revisionUrl(tenantId, revisionNo), null, () -> {
            idempotency.execute(tenantId, "gateway.revision.publish", formKey, revisionNo, 200, () -> {
                revisions.publish(tenantId, revisionNo);
                return String.valueOf(revisionNo);
            });
            return "Revision " + revisionNo + " is live on this gateway instance now, on every other instance within seconds.";
        });
        revisions.refreshRuntime();
        return result;
    }

    // ------------------------------------------------------------------ upstreams

    @GetMapping("/ui/upstreams")
    @PreAuthorize(Roles.CAN_READ)
    public String upstreams(Model model) {
        model.addAttribute("upstreams", upstreams.list());
        model.addAttribute("runtime", runtime.current());
        model.addAttribute("caps", MeController.capabilities(currentActor.get()));
        return "ui/upstreams";
    }

    @PostMapping("/ui/upstreams")
    @PreAuthorize(Roles.CAN_MANAGE_UPSTREAMS)
    public String putUpstream(@RequestParam String code, @RequestParam String name, @RequestParam String targetUri,
                              @RequestParam Integer connectTimeoutMs, @RequestParam Integer responseTimeoutMs,
                              @RequestParam(defaultValue = "false") boolean enabled, @RequestParam(required = false) Long rowVersion,
                              RedirectAttributes redirect) {
        UpstreamRequest req = new UpstreamRequest(name.trim(), targetUri.trim(), connectTimeoutMs, responseTimeoutMs, enabled);
        String result = command(redirect, "/ui/upstreams", req, () -> (upstreams.put(code.trim(), req, rowVersion) ? "Registered" : "Updated")
                + " upstream " + code.trim() + " - effective immediately");
        revisions.refreshRuntime();
        return result;
    }

    // ------------------------------------------------------------------ me, guide

    @GetMapping("/ui/me")
    public String me(@AuthenticationPrincipal OidcUser user, Model model) {
        model.addAttribute("me", me.me());
        model.addAttribute("idTokenClaims", user == null ? Map.of() : new TreeMap<>(user.getIdToken().getClaims()));
        model.addAttribute("tokenExpiresAt", user == null ? null : user.getIdToken().getExpiresAt());
        return "ui/me";
    }

    @GetMapping("/ui/guide")
    public String guide() {
        return "ui/guide";
    }

    // ------------------------------------------------------------------ helpers

    private interface Command {
        String run();
    }

    private String command(RedirectAttributes redirect, String target, Object form, Command command) {
        if (form != null) {
            Set<ConstraintViolation<Object>> violations = validator.validate(form);
            if (!violations.isEmpty()) {
                redirect.addFlashAttribute("flash", Flash.error(violations.stream()
                        .map(v -> v.getPropertyPath() + " " + v.getMessage()).sorted().collect(Collectors.joining("; "))));
                return "redirect:" + target;
            }
        }
        try {
            redirect.addFlashAttribute("flash", Flash.success(command.run()));
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, target);
        } catch (InvalidGatewayConfigException e) {
            redirect.addFlashAttribute("flash", Flash.error(e.getMessage() + " [INVALID_GATEWAY_CONFIG]"));
        } catch (org.springframework.security.access.AccessDeniedException e) {
            redirect.addFlashAttribute("flash", Flash.error("You do not have the role this action needs [ACCESS_DENIED]"));
        }
        return "redirect:" + target;
    }

    private static String tenantUrl(String tenantId) {
        return "/ui/tenants/" + tenantId;
    }

    private static String revisionUrl(String tenantId, long revisionNo) {
        return "/ui/tenants/" + tenantId + "/revisions/" + revisionNo;
    }
}
