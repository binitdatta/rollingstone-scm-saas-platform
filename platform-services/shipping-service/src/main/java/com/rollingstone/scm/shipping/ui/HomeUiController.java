package com.rollingstone.scm.shipping.ui;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import jakarta.servlet.http.HttpSession;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.rollingstone.scm.shipping.api.PlatformController;
import com.rollingstone.scm.shipping.change.BusinessAudit;
import com.rollingstone.scm.shipping.common.error.ApiException;
import com.rollingstone.scm.shipping.common.security.Actor;
import com.rollingstone.scm.shipping.common.security.CurrentActor;
import com.rollingstone.scm.shipping.engine.ShippingQueries;
import com.rollingstone.scm.shipping.outbox.OutboxEvent;
import com.rollingstone.scm.shipping.outbox.OutboxEventRepository;
import com.rollingstone.scm.shipping.tenant.TenantContext;
import com.rollingstone.scm.shipping.tenant.TenantRegistry;

/**
 * The pages around the shipping work: home, which tenant platform staff look at (kept in the HTTP session, sent to the
 * services exactly like the X-Tenant-Id header), the dashboard, the tenant registry, "me" and the intern guide.
 * Tenant users always see their own tenant.
 */
@Controller
public class HomeUiController {

    static final String SCOPE = "shippingScope";

    private final TenantContext tenants;
    private final TenantRegistry.Repository registry;
    private final BusinessAudit.Repository audits;
    private final OutboxEventRepository outbox;
    private final PlatformController platform;
    private final ShippingQueries queries;
    private final CurrentActor currentActor;

    public HomeUiController(TenantContext tenants, TenantRegistry.Repository registry, BusinessAudit.Repository audits, OutboxEventRepository outbox,
                            PlatformController platform, ShippingQueries queries, CurrentActor currentActor) {
        this.tenants = tenants;
        this.registry = registry;
        this.audits = audits;
        this.outbox = outbox;
        this.platform = platform;
        this.queries = queries;
        this.currentActor = currentActor;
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

    /** Adds the scope banner data and what the caller may do to every page that shows shipping data; returns the tenant to pass on. */
    public String scope(HttpSession session, Model model) {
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
        boolean live = a.tenantId() != null && s.status() == TenantRegistry.Status.ACTIVE;
        model.addAttribute("scope", s);
        model.addAttribute("caps", caps);
        model.addAttribute("canOperate", live);
        model.addAttribute("canShip", live && caps.contains("SHIP"));
        model.addAttribute("canSupervise", live && caps.contains("SUPERVISE"));
        model.addAttribute("canPlan", live && caps.contains("PLAN_TRANSPORT"));
        model.addAttribute("canFollow", live && caps.contains("FOLLOW_TRANSPORT"));
        model.addAttribute("canInvoice", live && caps.contains("ENTER_FREIGHT_INVOICE"));
        model.addAttribute("canDecideInvoice", live && caps.contains("DECIDE_FREIGHT_INVOICE"));
        model.addAttribute("canSwitch", tenants.canSeeAllTenants());
        if (tenants.canSeeAllTenants()) {
            model.addAttribute("scopes", registry.findAllByOrderByTenantCode());
        }
        return requested;
    }

    // ------------------------------------------------------------------ dashboard

    @GetMapping("/ui/dashboard")
    public String dashboard(HttpSession session, Model model) {
        String tenant = scope(session, model);
        TenantContext.Scope s = (TenantContext.Scope) model.getAttribute("scope");
        model.addAttribute("recent", audits.findByTenantIdOrderByOccurredAtDescAuditIdDesc(s.tenantId(), org.springframework.data.domain.PageRequest.of(0, 12)));
        model.addAttribute("shipping", s.template() ? null : queries.dashboard(tenant));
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

    @GetMapping("/ui/tenants")
    public String tenantsPage(HttpSession session, Model model) {
        scope(session, model);
        model.addAttribute("tenants", platform.tenants());
        return "ui/tenants";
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
}
