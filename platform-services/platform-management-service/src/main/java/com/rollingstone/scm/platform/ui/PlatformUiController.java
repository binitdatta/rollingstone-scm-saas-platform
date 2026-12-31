package com.rollingstone.scm.platform.ui;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.rollingstone.scm.platform.catalog.CatalogService;
import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.security.Actor;
import com.rollingstone.scm.platform.common.security.CurrentActor;
import com.rollingstone.scm.platform.common.security.MeController;
import com.rollingstone.scm.platform.outbox.OutboxEvent;
import com.rollingstone.scm.platform.outbox.OutboxQueryService;
import com.rollingstone.scm.platform.provisioning.ProvisioningService;
import com.rollingstone.scm.platform.tenant.TenantRepository;
import com.rollingstone.scm.platform.tenant.TenantService;
import com.rollingstone.scm.platform.ui.UiSupport.Flash;

/** Landing page, dashboard, catalog, operations, "my access" and the intern demo guide. */
@Controller
public class PlatformUiController {

    private final TenantService tenants;
    private final TenantRepository tenantRepository;
    private final CatalogService catalog;
    private final OutboxQueryService outbox;
    private final ProvisioningService provisioning;
    private final CurrentActor currentActor;
    private final MeController me;

    public PlatformUiController(TenantService tenants, TenantRepository tenantRepository, CatalogService catalog,
                                OutboxQueryService outbox, ProvisioningService provisioning, CurrentActor currentActor,
                                MeController me) {
        this.tenants = tenants;
        this.tenantRepository = tenantRepository;
        this.catalog = catalog;
        this.outbox = outbox;
        this.provisioning = provisioning;
        this.currentActor = currentActor;
        this.me = me;
    }

    /** Public landing page (no data, only what the service is and a sign-in button). */
    @GetMapping("/")
    public String home() {
        return "index";
    }

    @GetMapping("/ui")
    public String ui() {
        return "redirect:/ui/dashboard";
    }

    @GetMapping("/ui/dashboard")
    public String dashboard(Model model) {
        Actor actor = currentActor.get();
        model.addAttribute("counts", tenants.countByStatus());
        model.addAttribute("moduleCount", catalog.listModules().size());
        model.addAttribute("planCount", catalog.listPlans().size());
        if (actor.isPlatformStaff()) {
            model.addAttribute("outboxStats", outbox.stats());
            model.addAttribute("recentJobs", provisioning.recentAcrossTenants());
            Map<Long, String> tenantCodes = new LinkedHashMap<>();
            tenantRepository.findAll().forEach(t -> tenantCodes.put(t.getId(), t.getTenantCode()));
            Map<Long, String> tenantIds = new LinkedHashMap<>();
            tenantRepository.findAll().forEach(t -> tenantIds.put(t.getId(), t.getPublicId()));
            model.addAttribute("tenantCodes", tenantCodes);
            model.addAttribute("tenantIds", tenantIds);
        } else if (actor.tenantId() != null) {
            try {
                model.addAttribute("myTenant", tenants.get(actor.tenantId()));
            } catch (ApiException e) {
                // tenant claim points at a tenant that does not exist: show the dashboard without it
            }
        }
        return "ui/dashboard";
    }

    @GetMapping("/ui/catalog")
    public String catalog(Model model) {
        model.addAttribute("modules", catalog.listModules());
        model.addAttribute("plans", catalog.listPlans());
        return "ui/catalog";
    }

    @GetMapping("/ui/operations/outbox")
    public String outbox(@RequestParam(required = false) OutboxEvent.Status status, @RequestParam(defaultValue = "0") int page,
                         Model model) {
        model.addAttribute("stats", outbox.stats());
        model.addAttribute("page", outbox.search(status, null, PageRequest.of(Math.min(Math.max(page, 0), Integer.MAX_VALUE / 25), 25)));
        model.addAttribute("status", status);
        model.addAttribute("statuses", OutboxEvent.Status.values());
        return "ui/operations/outbox";
    }

    @PostMapping("/ui/operations/outbox/{eventId}/retry")
    public String retry(@PathVariable String eventId, RedirectAttributes redirect) {
        try {
            outbox.retry(eventId);
            redirect.addFlashAttribute("flash", Flash.success("Event " + eventId + " re-queued for publication."));
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, "/ui/operations/outbox");
        }
        return "redirect:/ui/operations/outbox?status=PENDING";
    }

    /** What the platform sees about the signed-in user: the claims behind every authorization decision. */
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
}
