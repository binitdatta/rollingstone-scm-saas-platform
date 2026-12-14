package com.rollingstone.scm.audit.ui;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import com.rollingstone.scm.audit.common.error.ApiException;
import com.rollingstone.scm.audit.common.security.Actor;
import com.rollingstone.scm.audit.common.security.CurrentActor;
import com.rollingstone.scm.audit.common.security.MeController;
import com.rollingstone.scm.audit.event.AuditTypes;
import com.rollingstone.scm.audit.export.ExportDtos;
import com.rollingstone.scm.audit.export.ExportService;
import com.rollingstone.scm.audit.governance.GovernanceDtos;
import com.rollingstone.scm.audit.governance.GovernanceService;
import com.rollingstone.scm.audit.ingestion.AuditIngestionFailure;
import com.rollingstone.scm.audit.operations.IngestionOpsService;
import com.rollingstone.scm.audit.query.AuditQueryDtos;
import com.rollingstone.scm.audit.query.AuditQueryService;
import com.rollingstone.scm.audit.ui.UiSupport.Flash;

/**
 * Server-rendered UI. Every page calls the same services as the REST API, so the same three security layers and
 * the same self-auditing apply: the UI is just another client.
 */
@Controller
public class AuditUiController {

    private final AuditQueryService queries;
    private final GovernanceService governance;
    private final ExportService exports;
    private final IngestionOpsService ops;
    private final MeController me;
    private final CurrentActor currentActor;
    private final Validator validator;

    public AuditUiController(AuditQueryService queries, GovernanceService governance, ExportService exports,
                             IngestionOpsService ops, MeController me, CurrentActor currentActor, Validator validator) {
        this.queries = queries;
        this.governance = governance;
        this.exports = exports;
        this.ops = ops;
        this.me = me;
        this.currentActor = currentActor;
        this.validator = validator;
    }

    @GetMapping("/")
    public String index() {
        return "index";
    }

    @GetMapping("/ui/dashboard")
    public String dashboard(Model model) {
        Actor a = currentActor.get();
        boolean reader = a.hasRole("AUDITOR") || a.hasRole("SECURITY_ADMIN") || a.hasRole("PLATFORM_ADMIN") || a.hasRole("TENANT_ADMIN");
        if (reader) {
            model.addAttribute("stats", queries.stats(Duration.ofHours(24)));
        }
        if (a.hasRole("SECURITY_ADMIN") || a.hasRole("PLATFORM_ADMIN") || a.hasRole("PLATFORM_SUPPORT")) {
            model.addAttribute("lag", ops.lag());
        }
        model.addAttribute("capabilities", MeController.capabilities(a));
        return "ui/dashboard";
    }

    // ------------------------------------------------------------------ audit trail

    @GetMapping("/ui/events")
    public String events(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
                         @RequestParam(required = false) String tenantId,
                         @RequestParam(required = false) AuditTypes.Category category,
                         @RequestParam(required = false) String eventType,
                         @RequestParam(required = false) AuditTypes.Outcome outcome,
                         @RequestParam(required = false) AuditTypes.Severity minSeverity,
                         @RequestParam(required = false) String actorSubject,
                         @RequestParam(required = false) String resourceType,
                         @RequestParam(required = false) String resourceId,
                         @RequestParam(required = false) String correlationId,
                         @RequestParam(required = false) String sourceService,
                         @RequestParam(required = false) String cursor,
                         @RequestParam(defaultValue = "50") int size,
                         Model model) {
        AuditQueryDtos.Criteria criteria = new AuditQueryDtos.Criteria(utc(from), utc(to), tenantId, category, eventType,
                outcome, minSeverity, actorSubject, resourceType, resourceId, correlationId, sourceService);
        AuditQueryDtos.SearchPage page = queries.search(criteria, cursor, size);
        model.addAttribute("page", page);
        model.addAttribute("f", criteria);
        model.addAttribute("fromValue", local(page.from()));
        model.addAttribute("toValue", local(page.to()));
        model.addAttribute("categories", AuditTypes.Category.values());
        model.addAttribute("outcomes", AuditTypes.Outcome.values());
        model.addAttribute("severities", AuditTypes.Severity.values());
        model.addAttribute("firstPage", cursor == null || cursor.isBlank());
        if (page.nextCursor() != null) {
            model.addAttribute("nextUrl", ServletUriComponentsBuilder.fromCurrentRequest()
                    .replaceQueryParam("cursor", page.nextCursor()).replaceQueryParam("from", local(page.from()))
                    .replaceQueryParam("to", local(page.to())).build().toUriString());
        }
        return "ui/events";
    }

    @GetMapping("/ui/events/{eventId}")
    public String event(@PathVariable String eventId, Model model) {
        model.addAttribute("e", queries.get(eventId));
        return "ui/event";
    }

    // ------------------------------------------------------------------ governance

    @GetMapping("/ui/governance")
    public String governance(Model model) {
        Actor a = currentActor.get();
        boolean governs = (a.hasRole("SECURITY_ADMIN") || a.hasRole("PLATFORM_ADMIN")) && a.tenantId() == null;
        model.addAttribute("policies", governance.listPolicies());
        model.addAttribute("holds", governance.listHolds());
        model.addAttribute("governs", governs);
        if (governs) {
            model.addAttribute("preview", governance.preview());
        }
        model.addAttribute("categories", AuditTypes.Category.values());
        return "ui/governance";
    }

    @PostMapping("/ui/governance/policies")
    public String createPolicy(@RequestParam String policyCode, @RequestParam(required = false) String tenantId,
                               @RequestParam AuditTypes.Category eventCategory, @RequestParam Integer onlineRetentionDays,
                               @RequestParam Integer archiveRetentionDays, RedirectAttributes redirect) {
        var cmd = new GovernanceDtos.CreatePolicy(policyCode.trim(), blank(tenantId), eventCategory, onlineRetentionDays, archiveRetentionDays);
        return command(redirect, "/ui/governance", cmd, () -> "Retention policy " + governance.createPolicy(cmd).policyCode() + " created");
    }

    @PostMapping("/ui/governance/policies/{code}/state")
    public String policyState(@PathVariable String code, @RequestParam boolean enabled, RedirectAttributes redirect) {
        return command(redirect, "/ui/governance", null,
                () -> "Policy " + code + (governance.setPolicyEnabled(code, enabled).enabled() ? " enabled" : " disabled"));
    }

    @PostMapping("/ui/governance/holds")
    public String createHold(@RequestParam String holdCode, @RequestParam(required = false) String tenantId,
                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime fromTime,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime toTime,
                             @RequestParam String reason, RedirectAttributes redirect) {
        var cmd = new GovernanceDtos.CreateHold(holdCode.trim(), blank(tenantId), utc(fromTime), utc(toTime), reason);
        return command(redirect, "/ui/governance", cmd, () -> "Legal hold " + governance.createHold(cmd).holdCode() + " placed");
    }

    @PostMapping("/ui/governance/holds/{code}/release")
    public String releaseHold(@PathVariable String code, RedirectAttributes redirect) {
        return command(redirect, "/ui/governance", null, () -> "Legal hold " + governance.releaseHold(code).holdCode() + " released");
    }

    // ------------------------------------------------------------------ exports

    @GetMapping("/ui/exports")
    public String exportList(Model model) {
        model.addAttribute("exports", exports.list());
        model.addAttribute("categories", AuditTypes.Category.values());
        model.addAttribute("outcomes", AuditTypes.Outcome.values());
        model.addAttribute("defaultFrom", local(Instant.now().minus(Duration.ofDays(7))));
        model.addAttribute("defaultTo", local(Instant.now().plus(Duration.ofMinutes(1))));
        return "ui/exports";
    }

    @PostMapping("/ui/exports")
    public String requestExport(@RequestParam String purpose,
                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
                                @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
                                @RequestParam(required = false) String tenantId,
                                @RequestParam(required = false) AuditTypes.Category category,
                                @RequestParam(required = false) AuditTypes.Outcome outcome,
                                @RequestParam(required = false) String eventType,
                                @RequestParam(required = false) String actorSubject, RedirectAttributes redirect) {
        var cmd = new ExportDtos.CreateExport(purpose, utc(from), utc(to), blank(tenantId), category, outcome, blank(eventType),
                blank(actorSubject));
        return command(redirect, "/ui/exports", cmd,
                () -> "Export " + exports.request(cmd).exportId() + " queued - refresh in a few seconds");
    }

    @GetMapping("/ui/exports/{exportId}/download")
    public ResponseEntity<Resource> download(@PathVariable String exportId) {
        ExportService.Download d = exports.download(exportId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/gzip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(d.fileName()).build().toString())
                .header("X-Content-SHA256", d.sha256())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new FileSystemResource(d.file()));
    }

    // ------------------------------------------------------------------ ingestion operations

    @GetMapping("/ui/ingestion")
    public String ingestion(@RequestParam(required = false) AuditIngestionFailure.Status status,
                            @RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("lag", ops.lag());
        model.addAttribute("failures", ops.failures(status == null ? null : List.of(status), page, 20));
        model.addAttribute("status", status);
        model.addAttribute("statuses", AuditIngestionFailure.Status.values());
        return "ui/ingestion";
    }

    @PostMapping("/ui/ingestion/failures/{id}/retry")
    public String retry(@PathVariable long id, RedirectAttributes redirect) {
        return command(redirect, "/ui/ingestion", null, () -> {
            var r = ops.retry(id);
            return "Failure " + id + ": " + r.outcome() + " (now " + r.status() + ")";
        });
    }

    @PostMapping("/ui/ingestion/failures/{id}/discard")
    public String discard(@PathVariable long id, @RequestParam String reason, RedirectAttributes redirect) {
        return command(redirect, "/ui/ingestion", null, () -> "Failure " + ops.discard(id, reason).failureId() + " discarded");
    }

    @PostMapping("/ui/ingestion/keycloak/poll")
    public String pollKeycloak(RedirectAttributes redirect) {
        return command(redirect, "/ui/ingestion", null, () -> {
            var r = ops.pollKeycloak();
            return "Keycloak: " + r.userEventsStored() + " new user events, " + r.adminEventsStored() + " new admin events";
        });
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

    /** Validates the form object (if any), runs the command, and redirects with a flash message (post/redirect/get). */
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
        } catch (org.springframework.security.access.AccessDeniedException e) {
            redirect.addFlashAttribute("flash", Flash.error("You do not have the role this action needs [ACCESS_DENIED]"));
        }
        return "redirect:" + target;
    }

    /** HTML datetime-local inputs carry no zone; the UI works in UTC throughout (as the audit trail does). */
    private static Instant utc(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static String local(Instant t) {
        return t == null ? null : LocalDateTime.ofInstant(t, ZoneOffset.UTC).withNano(0).toString();
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    static String requestPath(HttpServletRequest r) {
        return r.getRequestURI();
    }
}
