package com.rollingstone.scm.reference.ui;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

import jakarta.servlet.http.HttpSession;
import jakarta.validation.ConstraintViolationException;

import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import tools.jackson.databind.node.ObjectNode;

import com.rollingstone.scm.reference.api.PlatformController;
import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.HandlerRegistry;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.ReferenceHandler;
import com.rollingstone.scm.reference.change.BusinessAudit;
import com.rollingstone.scm.reference.change.ReferenceService;
import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.common.json.JsonSupport;
import com.rollingstone.scm.reference.common.security.Actor;
import com.rollingstone.scm.reference.common.security.CurrentActor;
import com.rollingstone.scm.reference.functions.CalendarService;
import com.rollingstone.scm.reference.functions.ExternalIdService;
import com.rollingstone.scm.reference.functions.FxService;
import com.rollingstone.scm.reference.functions.PaymentTermService;
import com.rollingstone.scm.reference.functions.UomConversionService;
import com.rollingstone.scm.reference.model.GovernedEntity;
import com.rollingstone.scm.reference.outbox.OutboxEvent;
import com.rollingstone.scm.reference.outbox.OutboxEventRepository;
import com.rollingstone.scm.reference.tenant.TenantContext;
import com.rollingstone.scm.reference.tenant.TenantRegistry;
import com.rollingstone.scm.reference.ui.UiSupport.Flash;

/**
 * Thymeleaf UI. One set of pages (list, detail, form) serves every reference type, driven by the same field metadata
 * as GET /api/v1/catalog. Every action calls the same services as the REST API: same roles, four-eyes rule,
 * optimistic locking, history and events.
 *
 * <p>Platform staff choose which tenant they look at (kept in the HTTP session, sent to the services exactly like
 * the X-Tenant-Id header); tenant users always see their own tenant.</p>
 */
@Controller
public class ReferenceUiController {

    static final String SCOPE = "referenceScope";

    private final HandlerRegistry handlers;
    private final ReferenceService references;
    private final TenantContext tenants;
    private final TenantRegistry.Repository registry;
    private final BusinessAudit.Repository audits;
    private final OutboxEventRepository outbox;
    private final PlatformController platform;
    private final CalendarService calendars;
    private final UomConversionService uom;
    private final FxService fx;
    private final PaymentTermService paymentTerms;
    private final ExternalIdService externalIds;
    private final CurrentActor currentActor;
    private final JsonSupport json;

    public ReferenceUiController(HandlerRegistry handlers, ReferenceService references, TenantContext tenants, TenantRegistry.Repository registry,
                                 BusinessAudit.Repository audits, OutboxEventRepository outbox, PlatformController platform,
                                 CalendarService calendars, UomConversionService uom, FxService fx, PaymentTermService paymentTerms,
                                 ExternalIdService externalIds, CurrentActor currentActor, JsonSupport json) {
        this.handlers = handlers;
        this.references = references;
        this.tenants = tenants;
        this.registry = registry;
        this.audits = audits;
        this.outbox = outbox;
        this.platform = platform;
        this.calendars = calendars;
        this.uom = uom;
        this.fx = fx;
        this.paymentTerms = paymentTerms;
        this.externalIds = externalIds;
        this.currentActor = currentActor;
        this.json = json;
    }

    @GetMapping("/")
    public String index() {
        return "index";
    }

    // ------------------------------------------------------------------ scope (platform staff)

    @PostMapping("/ui/scope")
    public String scope(@RequestParam(required = false) String tenantId, HttpSession session, RedirectAttributes redirect) {
        if (tenantId == null || tenantId.isBlank() || TenantRegistry.PLATFORM.equals(tenantId)) {
            session.removeAttribute(SCOPE);
        } else {
            try {
                TenantContext.Scope s = tenants.read(tenantId.trim());
                session.setAttribute(SCOPE, s.tenantId());
            } catch (ApiException e) {
                return UiSupport.redirectWithError(redirect, e, "/ui/dashboard");
            }
        }
        return "redirect:/ui/dashboard";
    }

    /** Adds the scope banner data to every page that works on reference data; returns the tenant to pass on. */
    private String scope(HttpSession session, Model model) {
        String requested = (String) session.getAttribute(SCOPE);
        TenantContext.Scope s;
        try {
            s = tenants.read(requested);
        } catch (ApiException e) {
            session.removeAttribute(SCOPE);
            requested = null;
            s = tenants.read(null);
        }
        Actor a = currentActor.get();
        List<String> caps = PlatformController.capabilities(a);
        boolean own = a.tenantId() != null;
        boolean writable = s.status() == TenantRegistry.Status.ACTIVE && (own || s.template());
        model.addAttribute("scope", s);
        model.addAttribute("caps", caps);
        model.addAttribute("canEdit", writable && (caps.contains("EDIT_OWN_TENANT") || caps.contains("EDIT_TEMPLATE") && s.template()));
        model.addAttribute("canApprove", writable && (caps.contains("APPROVE_OWN_TENANT") || caps.contains("APPROVE_TEMPLATE") && s.template()));
        model.addAttribute("canSwitch", tenants.canSeeAllTenants());
        if (tenants.canSeeAllTenants()) {
            model.addAttribute("scopes", registry.findAllByOrderByTenantCode());
        }
        model.addAttribute("groups", groups());
        return requested;
    }

    private static Map<String, List<RefType>> groups() {
        Map<String, List<RefType>> g = new LinkedHashMap<>();
        for (RefType t : RefType.values()) {
            g.computeIfAbsent(t.group(), k -> new ArrayList<>()).add(t);
        }
        return g;
    }

    // ------------------------------------------------------------------ dashboard

    public record TypeCount(RefType type, long active, long draft, long total) {
    }

    @GetMapping("/ui/dashboard")
    public String dashboard(HttpSession session, Model model) {
        String tenant = scope(session, model);
        TenantContext.Scope s = (TenantContext.Scope) model.getAttribute("scope");
        List<TypeCount> counts = new ArrayList<>();
        long drafts = 0;
        for (RefType t : RefType.values()) {
            var repo = handlers.get(t).repository();
            long draft = repo.countByTenantIdAndLifecycleStatus(s.tenantId(), GovernedEntity.Lifecycle.DRAFT);
            drafts += draft;
            counts.add(new TypeCount(t, repo.countByTenantIdAndLifecycleStatus(s.tenantId(), GovernedEntity.Lifecycle.ACTIVE), draft,
                    repo.countByTenantId(s.tenantId())));
        }
        model.addAttribute("counts", counts);
        model.addAttribute("drafts", drafts);
        model.addAttribute("recent", audits.findByTenantIdOrderByOccurredAtDescAuditIdDesc(s.tenantId(), PageRequest.of(0, 12)));
        if (tenants.canSeeAllTenants()) {
            Map<String, Long> ob = new LinkedHashMap<>();
            for (OutboxEvent.Status st : OutboxEvent.Status.values()) {
                ob.put(st.name(), outbox.countByPublishStatus(st));
            }
            model.addAttribute("outbox", ob);
        }
        model.addAttribute("tenantParam", tenant);
        return "ui/dashboard";
    }

    // ------------------------------------------------------------------ list / detail

    @GetMapping("/ui/ref/{collection}")
    public String list(@PathVariable String collection, @RequestParam(required = false) String status, @RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = scope(session, model);
        RefType type = handlers.byPath(collection);
        model.addAttribute("type", type);
        model.addAttribute("fields", listFields(handlers.get(type).fields()));
        model.addAttribute("page", references.list(type, tenant, status, q, page, 25));
        model.addAttribute("status", status);
        model.addAttribute("q", q);
        model.addAttribute("creatable", true);
        return "ui/list";
    }

    @GetMapping("/ui/ref/{collection}/{key}")
    public String detail(@PathVariable String collection, @PathVariable String key, HttpSession session, Model model) {
        String tenant = scope(session, model);
        RefType type = handlers.byPath(collection);
        ReferenceHandler<GovernedEntity, Object> h = handlers.get(type);
        Map<String, Object> view = references.get(type, tenant, key);
        model.addAttribute("type", type);
        model.addAttribute("handler", h);
        model.addAttribute("fields", h.fields());
        model.addAttribute("r", view);
        model.addAttribute("history", references.history(type, tenant, key));
        model.addAttribute("mine", currentActor.get().wrote((String) view.get("updatedBy")));
        if (type.coded()) {
            model.addAttribute("links", externalIds.list(tenant, type, key));
        }
        if (type == RefType.BUSINESS_CALENDAR) {
            model.addAttribute("schedule", calendars.schedule(tenant, key));
            model.addAttribute("today", LocalDate.now());
        }
        return "ui/detail";
    }

    // ------------------------------------------------------------------ create / edit

    @GetMapping("/ui/ref/{collection}/new")
    public String newForm(@PathVariable String collection, HttpSession session, Model model) {
        String tenant = scope(session, model);
        RefType type = handlers.byPath(collection);
        form(model, type, tenant, null);
        model.addAttribute("formKey", UUID.randomUUID().toString());
        return "ui/form";
    }

    @GetMapping("/ui/ref/{collection}/{key}/edit")
    public String editForm(@PathVariable String collection, @PathVariable String key, HttpSession session, Model model) {
        String tenant = scope(session, model);
        RefType type = handlers.byPath(collection);
        form(model, type, tenant, references.get(type, tenant, key));
        return "ui/form";
    }

    @PostMapping("/ui/ref/{collection}")
    public String create(@PathVariable String collection, @RequestParam MultiValueMap<String, String> form, HttpSession session,
                         RedirectAttributes redirect) {
        RefType type = handlers.byPath(collection);
        String tenant = (String) session.getAttribute(SCOPE);
        String back = "/ui/ref/" + collection + "/new";
        try {
            ReferenceService.Created c = references.create(type, tenant, body(type, form, true), form.getFirst("formKey"));
            redirect.addFlashAttribute("flash", Flash.success(type.label() + ": " + c.view().get("key") + (c.replayed()
                    ? " was already created by this form (idempotent replay)" : " created as " + c.view().get("status"))));
            return "redirect:/ui/ref/" + collection + "/" + c.view().get("key");
        } catch (ApiException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            return UiSupport.redirectWithError(redirect, e, back);
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
            return "redirect:" + back;
        }
    }

    @PostMapping("/ui/ref/{collection}/{key}/edit")
    public String update(@PathVariable String collection, @PathVariable String key, @RequestParam MultiValueMap<String, String> form,
                         HttpSession session, RedirectAttributes redirect) {
        RefType type = handlers.byPath(collection);
        String tenant = (String) session.getAttribute(SCOPE);
        String back = "/ui/ref/" + collection + "/" + key + "/edit";
        try {
            Map<String, Object> v = references.update(type, tenant, key, version(form.getFirst("version")), body(type, form, false));
            redirect.addFlashAttribute("flash", Flash.success(type.label() + ": " + key + " saved (version " + v.get("version") + ")"));
            return "redirect:/ui/ref/" + collection + "/" + key;
        } catch (ApiException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            return UiSupport.redirectWithError(redirect, e, back);
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
            return "redirect:" + back;
        }
    }

    @PostMapping("/ui/ref/{collection}/{key}/{action:approve|reject|deactivate|reactivate|archive}")
    public String transition(@PathVariable String collection, @PathVariable String key, @PathVariable String action,
                             @RequestParam(required = false) String version, @RequestParam(required = false) String comment,
                             @RequestParam(required = false) String back, HttpSession session, RedirectAttributes redirect) {
        RefType type = handlers.byPath(collection);
        String tenant = (String) session.getAttribute(SCOPE);
        String target = back != null && back.startsWith("/ui/") && !back.startsWith("//") ? back : "/ui/ref/" + collection + "/" + key;
        return command(redirect, target, () -> {
            Map<String, Object> v = references.transition(type, tenant, key, version(version), ReferenceService.parseAction(action),
                    comment == null || comment.isBlank() ? null : comment);
            return type.label() + ": " + key + " " + action + (action.endsWith("e") ? "d" : "ed") + " - now " + v.get("status");
        });
    }

    // ------------------------------------------------------------------ calendar maintenance

    @PostMapping("/ui/ref/business-calendars/{code}/weekdays")
    public String weekdays(@PathVariable String code, @RequestParam(required = false) List<Integer> working, @RequestParam String version,
                           HttpSession session, RedirectAttributes redirect) {
        Map<Integer, Boolean> pattern = new TreeMap<>();
        for (int d = 1; d <= 7; d++) {
            pattern.put(d, working != null && working.contains(d));
        }
        return command(redirect, calendarUrl(code), () -> {
            calendars.setWeekdays((String) session.getAttribute(SCOPE), code, version(version), pattern);
            return "Working week of " + code + " saved";
        });
    }

    @PostMapping("/ui/ref/business-calendars/{code}/exceptions")
    public String addException(@PathVariable String code, @RequestParam String date, @RequestParam String reason,
                               @RequestParam(defaultValue = "false") boolean workingDay, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, calendarUrl(code), () -> {
            calendars.addException((String) session.getAttribute(SCOPE), code, null, parseDate(date), workingDay, reason);
            return (workingDay ? "Extra working day " : "Holiday ") + date + " added to " + code;
        });
    }

    @PostMapping("/ui/ref/business-calendars/{code}/exceptions/{date}/remove")
    public String removeException(@PathVariable String code, @PathVariable String date, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, calendarUrl(code), () -> {
            calendars.removeException((String) session.getAttribute(SCOPE), code, null, parseDate(date));
            return date + " removed from " + code + " (archived; it stays in the history)";
        });
    }

    // ------------------------------------------------------------------ external ids

    @PostMapping("/ui/ref/{collection}/{key}/external-identifiers")
    public String link(@PathVariable String collection, @PathVariable String key, @RequestParam String sourceSystem,
                       @RequestParam String externalId, HttpSession session, RedirectAttributes redirect) {
        RefType type = handlers.byPath(collection);
        return command(redirect, "/ui/ref/" + collection + "/" + key, () -> {
            externalIds.link((String) session.getAttribute(SCOPE),
                    new ExternalIdService.LinkRequest(type.name(), key, sourceSystem.trim().toUpperCase(), externalId.trim()));
            return key + " linked to " + sourceSystem.trim().toUpperCase() + " id " + externalId.trim();
        });
    }

    @PostMapping("/ui/ref/{collection}/{key}/external-identifiers/remove")
    public String unlink(@PathVariable String collection, @PathVariable String key, @RequestParam String sourceSystem,
                         @RequestParam String externalId, HttpSession session, RedirectAttributes redirect) {
        RefType type = handlers.byPath(collection);
        return command(redirect, "/ui/ref/" + collection + "/" + key, () -> {
            externalIds.unlink((String) session.getAttribute(SCOPE), type.name(), sourceSystem, externalId);
            return "Link to " + sourceSystem + " id " + externalId + " removed";
        });
    }

    // ------------------------------------------------------------------ approvals, tools, tenants

    @GetMapping("/ui/approvals")
    public String approvals(HttpSession session, Model model) {
        String tenant = scope(session, model);
        model.addAttribute("drafts", references.pendingApprovals(tenant));
        return "ui/approvals";
    }

    @GetMapping("/ui/tools")
    public String tools(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        String tenant = scope(session, model);
        model.addAttribute("p", p.toSingleValueMap());
        String tool = p.getFirst("tool");
        if (tool != null) {
            try {
                Object result = switch (tool) {
                    case "uom" -> uom.convert(tenant, p.getFirst("from"), p.getFirst("to"), decimal(p.getFirst("quantity"), "quantity"));
                    case "fx" -> fx.convert(tenant, p.getFirst("from"), p.getFirst("to"), decimal(p.getFirst("amount"), "amount"),
                            blank(p.getFirst("at")) ? null : instant(p.getFirst("at")), p.getFirst("rateType"));
                    case "workingDays" -> calendars.workingDays(tenant, p.getFirst("calendar"), parseDate(p.getFirst("from")),
                            parseDate(p.getFirst("to")));
                    case "addDays" -> calendars.addWorkingDays(tenant, p.getFirst("calendar"), parseDate(p.getFirst("date")),
                            integer(p.getFirst("days")));
                    case "payment" -> paymentTerms.schedule(tenant, p.getFirst("term"), parseDate(p.getFirst("invoiceDate")),
                            blank(p.getFirst("amount")) ? null : decimal(p.getFirst("amount"), "amount"),
                            blank(p.getFirst("currency")) ? null : p.getFirst("currency"),
                            blank(p.getFirst("calendar")) ? null : p.getFirst("calendar"));
                    default -> null;
                };
                model.addAttribute("tool", tool);
                model.addAttribute("result", result);
                model.addAttribute("resultJson", result == null ? null : json.pretty(json.write(result)));
            } catch (ApiException e) {
                model.addAttribute("tool", tool);
                model.addAttribute("toolError", e.getMessage() + " [" + e.errorCode() + "]");
            }
        }
        TenantContext.Scope s = (TenantContext.Scope) model.getAttribute("scope");
        model.addAttribute("unitCodes", codes(RefType.UNIT_OF_MEASURE, s.tenantId()));
        model.addAttribute("currencyCodes", codes(RefType.CURRENCY, s.tenantId()));
        model.addAttribute("calendarCodes", codes(RefType.BUSINESS_CALENDAR, s.tenantId()));
        model.addAttribute("termCodes", codes(RefType.PAYMENT_TERM, s.tenantId()));
        return "ui/tools";
    }

    @GetMapping("/ui/tenants")
    public String tenantsPage(HttpSession session, Model model) {
        scope(session, model);
        model.addAttribute("tenants", platform.tenants());
        return "ui/tenants";
    }

    @PostMapping("/ui/tenants/{tenantId}/apply-template")
    public String applyTemplate(@PathVariable String tenantId, RedirectAttributes redirect) {
        return command(redirect, "/ui/tenants", () -> {
            Map<String, Integer> counts = platform.applyTemplate(tenantId);
            int total = counts.values().stream().mapToInt(Integer::intValue).sum();
            return "Template applied: " + total + " row(s) added" + (total == 0 ? " - the tenant already had everything" : " " + counts);
        });
    }

    @GetMapping("/ui/me")
    public String me(@AuthenticationPrincipal OidcUser user, Model model) {
        model.addAttribute("me", platform.me());
        model.addAttribute("idTokenClaims", user == null ? Map.of() : new TreeMap<>(user.getIdToken().getClaims()));
        model.addAttribute("tokenExpiresAt", user == null ? null : user.getIdToken().getExpiresAt());
        return "ui/me";
    }

    @GetMapping("/ui/guide")
    public String guide() {
        return "ui/guide";
    }

    // ------------------------------------------------------------------ helpers

    /** The fields worth a column in lists: short ones, not descriptions. */
    private static List<FieldSpec> listFields(List<FieldSpec> fields) {
        return fields.stream().filter(f -> !f.name().equals("description") && !f.name().equals("name") && !f.name().equals("code"))
                .limit(4).toList();
    }

    private void form(Model model, RefType type, String tenant, Map<String, Object> current) {
        ReferenceHandler<GovernedEntity, Object> h = handlers.get(type);
        TenantContext.Scope s = (TenantContext.Scope) model.getAttribute("scope");
        model.addAttribute("type", type);
        model.addAttribute("fields", h.fields());
        model.addAttribute("r", current);
        if (!model.containsAttribute("values")) {
            Map<String, String> values = new LinkedHashMap<>();
            if (current != null) {
                current.forEach((k, v) -> values.put(k, v == null ? "" : v.toString()));
            }
            model.addAttribute("values", values);
        }
        Map<String, List<String>> options = new LinkedHashMap<>();
        for (FieldSpec f : h.fields()) {
            if (f.ref() != null) {
                options.put(f.name(), codes(f.ref(), s.tenantId()));
            }
        }
        model.addAttribute("refOptions", options);
        model.addAttribute("locked", current != null && "ACTIVE".equals(current.get("status")) ? h.lockedWhenActive() : java.util.Set.of());
        model.addAttribute("immutable", current != null ? h.immutableFields() : java.util.Set.of());
    }

    private List<String> codes(RefType type, String tenantId) {
        ReferenceHandler<GovernedEntity, Object> h = handlers.get(type);
        return h.search(tenantId, GovernedEntity.Lifecycle.ACTIVE, null, PageRequest.of(0, 400)).stream().map(h::key).sorted().toList();
    }

    /** Form fields -> the same JSON body the REST API takes. Blank inputs are left out (null). */
    private ObjectNode body(RefType type, MultiValueMap<String, String> form, boolean create) {
        ObjectNode n = json.mapper().createObjectNode();
        ReferenceHandler<GovernedEntity, Object> h = handlers.get(type);
        for (FieldSpec f : h.fields()) {
            String raw = form.getFirst(f.name());
            if ("BOOLEAN".equals(f.kind())) {
                n.put(f.name(), raw != null && (raw.equals("true") || raw.equals("on")));
                continue;
            }
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String v = raw.trim();
            switch (f.kind()) {
                case "NUMBER" -> {
                    try {
                        n.put(f.name(), Integer.parseInt(v));
                    } catch (NumberFormatException e) {
                        n.put(f.name(), v);
                    }
                }
                case "DECIMAL" -> {
                    try {
                        n.put(f.name(), new BigDecimal(v));
                    } catch (NumberFormatException e) {
                        n.put(f.name(), v);
                    }
                }
                default -> n.put(f.name(), v);
            }
        }
        return n;
    }

    private interface Command {
        String run();
    }

    private static String command(RedirectAttributes redirect, String target, Command command) {
        try {
            redirect.addFlashAttribute("flash", Flash.success(command.run()));
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, target);
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
        }
        return "redirect:" + target;
    }

    private static String violations(ConstraintViolationException e) {
        return "Please correct: " + String.join("; ", e.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + " " + v.getMessage()).sorted().toList()) + " [VALIDATION_FAILED]";
    }

    private static String calendarUrl(String code) {
        return "/ui/ref/business-calendars/" + code;
    }

    private static Long version(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new ApiException.BadRequest("INVALID_VERSION", "version must be a number");
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static LocalDate parseDate(String s) {
        return parse(s, "date", () -> LocalDate.parse(s.trim()));
    }

    private static Instant instant(String s) {
        String v = s.trim();
        return parse(s, "at", () -> v.length() == 16 ? Instant.parse(v + ":00Z") : v.endsWith("Z") ? Instant.parse(v) : Instant.parse(v + "Z"));
    }

    private static BigDecimal decimal(String s, String name) {
        return parse(s, name, () -> new BigDecimal(s.trim()));
    }

    private static int integer(String s) {
        return parse(s, "days", () -> Integer.parseInt(s.trim()));
    }

    private static <T> T parse(String s, String name, Supplier<T> parser) {
        if (s == null || s.isBlank()) {
            throw new ApiException.BadRequest("MISSING_PARAMETER", name + " is required");
        }
        try {
            return parser.get();
        } catch (DateTimeParseException | NumberFormatException e) {
            throw new ApiException.BadRequest("INVALID_PARAMETER", name + ": '" + s + "' is not valid");
        }
    }
}
