package com.rollingstone.scm.platform.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.rollingstone.scm.platform.catalog.CatalogService;
import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.security.Actor;
import com.rollingstone.scm.platform.common.security.CurrentActor;
import com.rollingstone.scm.platform.common.security.Roles;
import com.rollingstone.scm.platform.common.web.Paging;
import com.rollingstone.scm.platform.identity.IdentityService;
import com.rollingstone.scm.platform.idempotency.IdempotencyService;
import com.rollingstone.scm.platform.organization.Organization;
import com.rollingstone.scm.platform.organization.OrganizationDtos.OrganizationResponse;
import com.rollingstone.scm.platform.organization.OrganizationService;
import com.rollingstone.scm.platform.placement.PlacementService;
import com.rollingstone.scm.platform.provisioning.ProvisioningJob;
import com.rollingstone.scm.platform.provisioning.ProvisioningService;
import com.rollingstone.scm.platform.settings.TenantSettingsService;
import com.rollingstone.scm.platform.settings.TenantSettingsService.FeatureFlagRequest;
import com.rollingstone.scm.platform.subscription.SubscriptionService;
import com.rollingstone.scm.platform.subscription.TenantSubscription;
import com.rollingstone.scm.platform.tenant.LifecycleRules;
import com.rollingstone.scm.platform.tenant.Tenant;
import com.rollingstone.scm.platform.tenant.TenantService;
import com.rollingstone.scm.platform.ui.UiForms.OrganizationForm;
import com.rollingstone.scm.platform.ui.UiForms.SubscriptionForm;
import com.rollingstone.scm.platform.ui.UiForms.TenantForm;
import com.rollingstone.scm.platform.ui.UiSupport.Flash;

/**
 * Tenant pages. Every read and write goes through the same secured services as the REST API, so the UI can never
 * show or change more than the API would allow. Writes follow post/redirect/get.
 */
@Controller
@RequestMapping("/ui/tenants")
public class TenantUiController {

    static final List<String> TABS = List.of("overview", "organizations", "subscriptions", "settings", "identity", "placement", "jobs");

    private final TenantService tenants;
    private final ProvisioningService provisioning;
    private final OrganizationService organizations;
    private final SubscriptionService subscriptions;
    private final TenantSettingsService settings;
    private final IdentityService identity;
    private final PlacementService placements;
    private final CatalogService catalog;
    private final IdempotencyService idempotency;
    private final CurrentActor currentActor;

    public TenantUiController(TenantService tenants, ProvisioningService provisioning, OrganizationService organizations,
                              SubscriptionService subscriptions, TenantSettingsService settings, IdentityService identity,
                              PlacementService placements, CatalogService catalog, IdempotencyService idempotency,
                              CurrentActor currentActor) {
        this.tenants = tenants;
        this.provisioning = provisioning;
        this.organizations = organizations;
        this.subscriptions = subscriptions;
        this.settings = settings;
        this.identity = identity;
        this.placements = placements;
        this.catalog = catalog;
        this.idempotency = idempotency;
        this.currentActor = currentActor;
    }

    // ------------------------------------------------------------------ list

    @GetMapping
    public String list(@RequestParam(required = false) Tenant.Status status, @RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "0") int page, Model model) {
        Page<Tenant> result = tenants.search(status, q, Paging.of(page, 15, Sort.by("tenantCode")));
        model.addAttribute("page", result);
        model.addAttribute("status", status);
        model.addAttribute("q", q);
        model.addAttribute("statuses", Tenant.Status.values());
        model.addAttribute("counts", tenants.countByStatus());
        return "ui/tenants/list";
    }

    // ------------------------------------------------------------------ create

    @GetMapping("/new")
    @PreAuthorize(Roles.IS_PLATFORM_ADMIN) // the service guards the write; this keeps non-admins off the empty form
    public String newForm(Model model) {
        TenantForm form = new TenantForm();
        form.setIdempotencyKey(UUID.randomUUID().toString());
        return showForm(model, form, null);
    }

    @PostMapping("/new")
    public String create(@Valid @ModelAttribute("form") TenantForm form, BindingResult binding, Model model,
                         RedirectAttributes redirect) {
        if (binding.hasErrors()) {
            return showForm(model, form, null);
        }
        try {
            IdempotencyService.Outcome outcome = idempotency.execute(IdempotencyService.PLATFORM_SCOPE, "tenant.create",
                    form.getIdempotencyKey(), form.toCreate(), 201, () -> tenants.create(form.toCreate()).getPublicId());
            redirect.addFlashAttribute("flash", Flash.success(outcome.replayed()
                    ? "This form was already submitted - showing the tenant it created."
                    : "Tenant " + form.getTenantCode() + " registered. Next: add a subscription, then run PROVISION."));
            return "redirect:/ui/tenants/" + outcome.reference();
        } catch (ApiException e) {
            model.addAttribute("flash", Flash.error(e.getMessage() + " [" + e.errorCode() + "]"));
            return showForm(model, form, null);
        }
    }

    // ------------------------------------------------------------------ edit

    @GetMapping("/{tenantId}/edit")
    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    public String editForm(@PathVariable String tenantId, Model model) {
        Tenant tenant = tenants.get(tenantId);
        return showForm(model, TenantForm.of(tenant), tenant);
    }

    @PostMapping("/{tenantId}/edit")
    public String update(@PathVariable String tenantId, @Valid @ModelAttribute("form") TenantForm form, BindingResult binding,
                         Model model, RedirectAttributes redirect) {
        Tenant tenant = tenants.get(tenantId);
        if (binding.hasErrors()) {
            return showForm(model, form, tenant);
        }
        try {
            tenants.update(tenantId, form.toUpdate(), form.getVersion());
            redirect.addFlashAttribute("flash", Flash.success("Tenant profile saved."));
            return "redirect:/ui/tenants/" + tenantId;
        } catch (ApiException e) {
            model.addAttribute("flash", Flash.error(e.getMessage() + " [" + e.errorCode() + "]"));
            return showForm(model, form, tenant);
        }
    }

    private String showForm(Model model, TenantForm form, Tenant tenant) {
        model.addAttribute("form", form);
        model.addAttribute("tenant", tenant);
        model.addAttribute("isolationModes", Tenant.IsolationMode.values());
        return "ui/tenants/form";
    }

    // ------------------------------------------------------------------ detail with tabs

    @GetMapping("/{tenantId}")
    public String detail(@PathVariable String tenantId, @RequestParam(defaultValue = "overview") String tab, Model model) {
        Tenant tenant = tenants.get(tenantId);
        Actor actor = currentActor.get();
        boolean staff = actor.isPlatformStaff();
        String activeTab = TABS.contains(tab) && !("placement".equals(tab) && !staff) ? tab : "overview";

        model.addAttribute("tenant", tenant);
        model.addAttribute("tab", activeTab);
        model.addAttribute("canAdmin", actor.hasRole(Roles.PLATFORM_ADMIN));
        model.addAttribute("canManageData", actor.hasRole(Roles.PLATFORM_ADMIN) || actor.hasRole(Roles.TENANT_ADMIN));
        model.addAttribute("isStaff", staff);
        model.addAttribute("operations", LifecycleRules.allowedOperations(tenant.getStatus()));

        switch (activeTab) {
            case "overview" -> {
                model.addAttribute("subscriptions", subscriptions.listSubscriptions(tenantId));
                model.addAttribute("entitlementCount", subscriptions.listEntitlements(tenantId).size());
                model.addAttribute("organizationCount", organizations.list(tenantId).size());
                model.addAttribute("recentJobs", provisioning.list(tenantId, Paging.of(0, 5, Sort.unsorted())).getContent());
            }
            case "organizations" -> {
                List<OrganizationResponse> orgs = organizations.list(tenantId);
                model.addAttribute("orgTree", tree(orgs));
                model.addAttribute("businessUnits", organizations.listBusinessUnits(tenantId, null));
                model.addAttribute("orgNames", orgs.stream().collect(java.util.stream.Collectors.toMap(
                        OrganizationResponse::organizationId, OrganizationResponse::organizationCode)));
                model.addAttribute("orgForm", new OrganizationForm());
                model.addAttribute("orgTypes", Organization.Type.values());
            }
            case "subscriptions" -> {
                model.addAttribute("subscriptions", subscriptions.listSubscriptions(tenantId));
                model.addAttribute("entitlements", subscriptions.listEntitlements(tenantId));
                model.addAttribute("plans", catalog.listPlans());
                model.addAttribute("subscriptionForm", new SubscriptionForm());
                model.addAttribute("subscriptionStatuses", TenantSubscription.Status.values());
            }
            case "settings" -> {
                model.addAttribute("configurations", settings.listConfigurations(tenantId));
                model.addAttribute("flags", settings.listFeatureFlags(tenantId));
            }
            case "identity" -> {
                model.addAttribute("providers", identity.listProviders(tenantId));
                model.addAttribute("principals", identity.listPrincipals(tenantId));
            }
            case "placement" -> model.addAttribute("placements", placements.list(tenantId));
            case "jobs" -> {
                List<ProvisioningService.JobView> jobs = new ArrayList<>();
                for (ProvisioningJob job : provisioning.list(tenantId, Paging.of(0, 20, Sort.unsorted())).getContent()) {
                    jobs.add(provisioning.get(tenantId, job.getId()));
                }
                model.addAttribute("jobs", jobs);
            }
            default -> throw new IllegalStateException(activeTab);
        }
        return "ui/tenants/detail";
    }

    /** Depth-first order with depth, so the template can indent a hierarchy without recursion. */
    public record TreeRow(OrganizationResponse org, int depth) {
    }

    static List<TreeRow> tree(List<OrganizationResponse> orgs) {
        Map<String, List<OrganizationResponse>> children = new HashMap<>();
        for (OrganizationResponse o : orgs) {
            children.computeIfAbsent(o.parentOrganizationId() == null ? "" : o.parentOrganizationId(), k -> new ArrayList<>()).add(o);
        }
        List<TreeRow> rows = new ArrayList<>();
        walk("", 0, children, rows);
        return rows;
    }

    private static void walk(String parent, int depth, Map<String, List<OrganizationResponse>> children, List<TreeRow> rows) {
        for (OrganizationResponse o : children.getOrDefault(parent, List.of())) {
            rows.add(new TreeRow(o, Math.min(depth, 3)));
            walk(o.organizationId(), depth + 1, children, rows);
        }
    }

    // ------------------------------------------------------------------ commands

    @PostMapping("/{tenantId}/lifecycle")
    public String lifecycle(@PathVariable String tenantId, @RequestParam ProvisioningJob.Operation operation,
                            @RequestParam String idempotencyKey, RedirectAttributes redirect) {
        try {
            idempotency.execute(tenantId, "tenant.lifecycle", idempotencyKey,
                    new com.rollingstone.scm.platform.provisioning.ProvisioningController.LifecycleCommand(operation), 202,
                    () -> String.valueOf(provisioning.request(tenantId, operation).getId()));
            redirect.addFlashAttribute("flash", Flash.success(operation + " accepted. The worker runs it in the background - "
                    + "refresh this tab to follow the steps."));
            return "redirect:/ui/tenants/" + tenantId + "?tab=jobs";
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, "/ui/tenants/" + tenantId);
        }
    }

    @PostMapping("/{tenantId}/organizations")
    public String createOrganization(@PathVariable String tenantId, @Valid @ModelAttribute("orgForm") OrganizationForm form,
                                     BindingResult binding, RedirectAttributes redirect) {
        String back = "/ui/tenants/" + tenantId + "?tab=organizations";
        if (binding.hasErrors()) {
            redirect.addFlashAttribute("flash", Flash.error("Organization not saved: " + binding.getFieldErrors().stream()
                    .map(e -> e.getField() + " " + e.getDefaultMessage()).toList()));
            return "redirect:" + back;
        }
        try {
            organizations.create(tenantId, form.toRequest());
            redirect.addFlashAttribute("flash", Flash.success("Organization " + form.getOrganizationCode() + " created."));
            return "redirect:" + back;
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, back);
        }
    }

    @PostMapping("/{tenantId}/subscriptions")
    public String createSubscription(@PathVariable String tenantId, @Valid @ModelAttribute("subscriptionForm") SubscriptionForm form,
                                     BindingResult binding, RedirectAttributes redirect) {
        String back = "/ui/tenants/" + tenantId + "?tab=subscriptions";
        if (binding.hasErrors()) {
            redirect.addFlashAttribute("flash", Flash.error("Subscription not saved: check plan, status and dates."));
            return "redirect:" + back;
        }
        try {
            subscriptions.createSubscription(tenantId, form.toRequest());
            redirect.addFlashAttribute("flash", Flash.success("Subscription to " + form.getPlanCode() + " added."));
            return "redirect:" + back;
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, back);
        }
    }

    @PostMapping("/{tenantId}/feature-flags/{featureCode}")
    public String toggleFlag(@PathVariable String tenantId, @PathVariable String featureCode, @RequestParam boolean enabled,
                             @RequestParam long version, RedirectAttributes redirect) {
        String back = "/ui/tenants/" + tenantId + "?tab=settings";
        try {
            var current = settings.getFeatureFlag(tenantId, featureCode);
            settings.putFeatureFlag(tenantId, featureCode, new FeatureFlagRequest(enabled, current.configuration()), version);
            redirect.addFlashAttribute("flash", Flash.success(featureCode + (enabled ? " enabled." : " disabled.")));
            return "redirect:" + back;
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, back);
        }
    }

    /** Fresh key per rendered lifecycle button. */
    @ModelAttribute("newIdempotencyKey")
    String newIdempotencyKey() {
        return UUID.randomUUID().toString();
    }
}
