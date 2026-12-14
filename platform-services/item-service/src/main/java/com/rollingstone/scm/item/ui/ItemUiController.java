package com.rollingstone.scm.item.ui;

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

import com.rollingstone.scm.item.api.PlatformController;
import com.rollingstone.scm.item.catalog.FieldSpec;
import com.rollingstone.scm.item.catalog.HandlerRegistry;
import com.rollingstone.scm.item.catalog.MasterType;
import com.rollingstone.scm.item.catalog.TypeHandler;
import com.rollingstone.scm.item.change.BusinessAudit;
import com.rollingstone.scm.item.change.MasterDataService;
import com.rollingstone.scm.item.common.error.ApiException;
import com.rollingstone.scm.item.common.json.JsonSupport;
import com.rollingstone.scm.item.common.security.Actor;
import com.rollingstone.scm.item.common.security.CurrentActor;
import com.rollingstone.scm.item.functions.ExternalIdService;
import com.rollingstone.scm.item.functions.ItemFunctions;
import com.rollingstone.scm.item.remote.OwnerServices;
import com.rollingstone.scm.item.model.GovernedEntity;
import com.rollingstone.scm.item.outbox.OutboxEvent;
import com.rollingstone.scm.item.outbox.OutboxEventRepository;
import com.rollingstone.scm.item.tenant.TenantContext;
import com.rollingstone.scm.item.tenant.TenantRegistry;
import com.rollingstone.scm.item.ui.UiSupport.Flash;

/**
 * Thymeleaf UI. One set of pages (list, detail, form) serves every master data type, driven by the same field metadata
 * as GET /api/v1/catalog. Every action calls the same services as the REST API: same roles, four-eyes rule,
 * optimistic locking, history and events.
 *
 * <p>Platform staff choose which tenant they look at (kept in the HTTP session, sent to the services exactly like
 * the X-Tenant-Id header); tenant users always see their own tenant.</p>
 */
@Controller
public class ItemUiController {

    static final String SCOPE = "itemScope";

    private final HandlerRegistry handlers;
    private final MasterDataService references;
    private final TenantContext tenants;
    private final TenantRegistry.Repository registry;
    private final BusinessAudit.Repository audits;
    private final OutboxEventRepository outbox;
    private final PlatformController platform;
    private final ItemFunctions functions;
    private final OwnerServices owners;
    private final ExternalIdService externalIds;
    private final CurrentActor currentActor;
    private final JsonSupport json;

    public ItemUiController(HandlerRegistry handlers, MasterDataService references, TenantContext tenants, TenantRegistry.Repository registry,
                                 BusinessAudit.Repository audits, OutboxEventRepository outbox, PlatformController platform,
                                 ItemFunctions functions, OwnerServices owners,
                                 ExternalIdService externalIds, CurrentActor currentActor, JsonSupport json) {
        this.handlers = handlers;
        this.references = references;
        this.tenants = tenants;
        this.registry = registry;
        this.audits = audits;
        this.outbox = outbox;
        this.platform = platform;
        this.functions = functions;
        this.owners = owners;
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

    /** Adds the scope banner data to every page that works on item data; returns the tenant to pass on. */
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

    private static Map<String, List<MasterType>> groups() {
        Map<String, List<MasterType>> g = new LinkedHashMap<>();
        for (MasterType t : MasterType.values()) {
            g.computeIfAbsent(t.group(), k -> new ArrayList<>()).add(t);
        }
        return g;
    }

    // ------------------------------------------------------------------ dashboard

    public record TypeCount(MasterType type, long active, long draft, long total) {
    }

    @GetMapping("/ui/dashboard")
    public String dashboard(HttpSession session, Model model) {
        String tenant = scope(session, model);
        TenantContext.Scope s = (TenantContext.Scope) model.getAttribute("scope");
        List<TypeCount> counts = new ArrayList<>();
        long drafts = 0;
        for (MasterType t : MasterType.values()) {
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
        MasterType type = handlers.byPath(collection);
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
        MasterType type = handlers.byPath(collection);
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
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
        return "ui/detail";
    }

    // ------------------------------------------------------------------ create / edit

    @GetMapping("/ui/ref/{collection}/new")
    public String newForm(@PathVariable String collection, @RequestParam Map<String, String> prefill, HttpSession session, Model model) {
        String tenant = scope(session, model);
        MasterType type = handlers.byPath(collection);
        if (!model.containsAttribute("values")) {
            // links such as "+ add address" pass the parent's code (?facilityCode=DC-CHI); only known fields are taken
            Map<String, String> values = new LinkedHashMap<>();
            handlers.get(type).fields().forEach(f -> {
                if (prefill.get(f.name()) != null) {
                    values.put(f.name(), prefill.get(f.name()));
                }
            });
            model.addAttribute("values", values);
        }
        form(model, type, tenant, null);
        model.addAttribute("formKey", UUID.randomUUID().toString());
        return "ui/form";
    }

    @GetMapping("/ui/ref/{collection}/{key}/edit")
    public String editForm(@PathVariable String collection, @PathVariable String key, HttpSession session, Model model) {
        String tenant = scope(session, model);
        MasterType type = handlers.byPath(collection);
        form(model, type, tenant, references.get(type, tenant, key));
        return "ui/form";
    }

    @PostMapping("/ui/ref/{collection}")
    public String create(@PathVariable String collection, @RequestParam MultiValueMap<String, String> form, HttpSession session,
                         RedirectAttributes redirect) {
        MasterType type = handlers.byPath(collection);
        String tenant = (String) session.getAttribute(SCOPE);
        String back = "/ui/ref/" + collection + "/new";
        try {
            MasterDataService.Created c = references.create(type, tenant, body(type, form, true), form.getFirst("formKey"));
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
        MasterType type = handlers.byPath(collection);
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
        MasterType type = handlers.byPath(collection);
        String tenant = (String) session.getAttribute(SCOPE);
        String target = back != null && back.startsWith("/ui/") && !back.startsWith("//") ? back : "/ui/ref/" + collection + "/" + key;
        return command(redirect, target, () -> {
            Map<String, Object> v = references.transition(type, tenant, key, version(version), MasterDataService.parseAction(action),
                    comment == null || comment.isBlank() ? null : comment);
            return type.label() + ": " + key + " " + action + (action.endsWith("e") ? "d" : "ed") + " - now " + v.get("status");
        });
    }

    // ------------------------------------------------------------------ external ids

    @PostMapping("/ui/ref/{collection}/{key}/external-identifiers")
    public String link(@PathVariable String collection, @PathVariable String key, @RequestParam String sourceSystem,
                       @RequestParam String externalId, HttpSession session, RedirectAttributes redirect) {
        MasterType type = handlers.byPath(collection);
        return command(redirect, "/ui/ref/" + collection + "/" + key, () -> {
            externalIds.link((String) session.getAttribute(SCOPE),
                    new ExternalIdService.LinkRequest(type.name(), key, sourceSystem.trim().toUpperCase(), externalId.trim()));
            return key + " linked to " + sourceSystem.trim().toUpperCase() + " id " + externalId.trim();
        });
    }

    @PostMapping("/ui/ref/{collection}/{key}/external-identifiers/remove")
    public String unlink(@PathVariable String collection, @PathVariable String key, @RequestParam String sourceSystem,
                         @RequestParam String externalId, HttpSession session, RedirectAttributes redirect) {
        MasterType type = handlers.byPath(collection);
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

    @GetMapping("/ui/items/{code}")
    public String itemProfile(@PathVariable String code, @RequestParam(required = false) java.math.BigDecimal kits, HttpSession session, Model model) {
        String tenant = scope(session, model);
        Map<String, Object> profile = functions.profile(tenant, code);
        model.addAttribute("i", profile);
        if (!((List<?>) profile.get("kitComponents")).isEmpty()) {
            try {
                model.addAttribute("explosion", functions.explode(tenant, code, kits == null ? java.math.BigDecimal.ONE : kits));
            } catch (ApiException e) {
                model.addAttribute("explosionError", e.getMessage());
            }
        }
        return "ui/item";
    }

    @GetMapping("/ui/categories")
    public String categoriesPage(HttpSession session, Model model) {
        String tenant = scope(session, model);
        model.addAttribute("tree", functions.categoryTree(tenant));
        return "ui/categories";
    }

    /** Scanner, unit converter, assortment and tariff on a day, expiring documents: each calls the same function as the REST API. */
    @GetMapping("/ui/tools")
    public String tools(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        String tenant = scope(session, model);
        TenantContext.Scope s = (TenantContext.Scope) model.getAttribute("scope");
        model.addAttribute("p", p.toSingleValueMap());
        String tool = p.getFirst("tool");
        String input = tool == null ? null : switch (tool) {
            case "scan" -> p.getFirst("barcode");
            case "assortment" -> p.getFirst("assortment");
            default -> p.getFirst("item");
        };
        if (tool != null && blank(input)) {
            model.addAttribute("tool", tool);          // a tool opened from the menu: show its empty form
        } else if (tool != null) {
            try {
                Object result = switch (tool) {
                    case "scan" -> functions.scan(tenant, p.getFirst("barcode") == null ? "" : p.getFirst("barcode").trim());
                    case "convert" -> functions.convert(tenant, p.getFirst("item"), decimal(p.getFirst("quantity")), p.getFirst("from"), p.getFirst("to"));
                    case "assortment" -> functions.assortmentOn(tenant, p.getFirst("assortment"), blank(p.getFirst("on")) ? null : java.time.LocalDate.parse(p.getFirst("on")));
                    case "tariff" -> functions.tariff(tenant, p.getFirst("item"), p.getFirst("country") == null ? "" : p.getFirst("country"),
                            blank(p.getFirst("on")) ? null : java.time.LocalDate.parse(p.getFirst("on")));
                    case "substitutes" -> functions.substitutes(tenant, p.getFirst("item"), blank(p.getFirst("quantity")) ? null : decimal(p.getFirst("quantity")));
                    default -> null;
                };
                model.addAttribute("tool", tool);
                model.addAttribute("result", result);
                model.addAttribute("resultJson", result == null ? null : json.pretty(json.write(result)));
            } catch (ApiException e) {
                model.addAttribute("tool", tool);
                model.addAttribute("toolError", e.getMessage() + " [" + e.errorCode() + "]");
            } catch (java.time.format.DateTimeParseException | NumberFormatException e) {
                model.addAttribute("tool", tool);
                model.addAttribute("toolError", "Please check the input: " + e.getMessage());
            }
        }
        model.addAttribute("itemCodes", codes(MasterType.ITEM, s.tenantId()));
        model.addAttribute("assortmentCodes", codes(MasterType.ASSORTMENT, s.tenantId()));
        model.addAttribute("expiring", functions.expiringDocuments(tenant, 90));
        model.addAttribute("ownerCheck", owners.describe());
        return "ui/tools";
    }

    private static java.math.BigDecimal decimal(String v) {
        if (v == null || v.isBlank()) {
            throw new ApiException.BadRequest("INVALID_QUANTITY", "quantity is required");
        }
        return new java.math.BigDecimal(v.trim());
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

    private void form(Model model, MasterType type, String tenant, Map<String, Object> current) {
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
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

    private List<String> codes(MasterType type, String tenantId) {
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        return h.search(tenantId, GovernedEntity.Lifecycle.ACTIVE, null, PageRequest.of(0, 400)).stream().map(h::key).sorted().toList();
    }

    /** Form fields -> the same JSON body the REST API takes. Blank inputs are left out (null). */
    private ObjectNode body(MasterType type, MultiValueMap<String, String> form, boolean create) {
        ObjectNode n = json.mapper().createObjectNode();
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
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
