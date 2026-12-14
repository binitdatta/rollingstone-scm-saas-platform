package com.rollingstone.scm.platform.catalog;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.platform.catalog.CatalogDtos.CreateModuleRequest;
import com.rollingstone.scm.platform.catalog.CatalogDtos.CreatePlanRequest;
import com.rollingstone.scm.platform.catalog.CatalogDtos.ModuleResponse;
import com.rollingstone.scm.platform.catalog.CatalogDtos.PlanModuleResponse;
import com.rollingstone.scm.platform.catalog.CatalogDtos.PlanResponse;
import com.rollingstone.scm.platform.catalog.CatalogDtos.UpdateModuleRequest;
import com.rollingstone.scm.platform.catalog.CatalogDtos.UpdatePlanRequest;
import com.rollingstone.scm.platform.catalog.CatalogRepositories.PlanModuleRepository;
import com.rollingstone.scm.platform.catalog.CatalogRepositories.PlatformModuleRepository;
import com.rollingstone.scm.platform.catalog.CatalogRepositories.SubscriptionPlanRepository;
import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.json.JsonSupport;
import com.rollingstone.scm.platform.common.security.Roles;
import com.rollingstone.scm.platform.outbox.OutboxWriter;

import tools.jackson.databind.JsonNode;

/** Platform product catalog: modules and plans. Read by everyone with a role, changed only by platform-admin. */
@Service
@Transactional(readOnly = true)
public class CatalogService {

    private final PlatformModuleRepository modules;
    private final SubscriptionPlanRepository plans;
    private final PlanModuleRepository planModules;
    private final JsonSupport json;
    private final OutboxWriter outbox;

    public CatalogService(PlatformModuleRepository modules, SubscriptionPlanRepository plans, PlanModuleRepository planModules,
                          JsonSupport json, OutboxWriter outbox) {
        this.modules = modules;
        this.plans = plans;
        this.planModules = planModules;
        this.json = json;
        this.outbox = outbox;
    }

    @PreAuthorize(Roles.CAN_READ)
    public List<ModuleResponse> listModules() {
        return modules.findAllByOrderByModuleCode().stream().map(ModuleResponse::of).toList();
    }

    @PreAuthorize(Roles.CAN_READ)
    public ModuleResponse getModule(String moduleCode) {
        return ModuleResponse.of(findModule(moduleCode));
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public ModuleResponse createModule(CreateModuleRequest request) {
        if (modules.existsById(request.moduleCode())) {
            throw new ApiException.Conflict("MODULE_EXISTS", "Module " + request.moduleCode() + " already exists");
        }
        PlatformModule module = modules.save(new PlatformModule(request.moduleCode(), request.moduleName(),
                request.description(), request.enabled()));
        publishModule(module, "PlatformModuleCreated");
        return ModuleResponse.of(module);
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public ModuleResponse updateModule(String moduleCode, UpdateModuleRequest request) {
        PlatformModule module = findModule(moduleCode);
        module.update(request.moduleName(), request.description(), request.enabled());
        publishModule(module, "PlatformModuleUpdated");
        return ModuleResponse.of(module);
    }

    @PreAuthorize(Roles.CAN_READ)
    public List<PlanResponse> listPlans() {
        Map<String, PlatformModule> byCode = modules.findAll().stream()
                .collect(Collectors.toMap(PlatformModule::getModuleCode, Function.identity()));
        return plans.findAllByOrderByPlanCode().stream().map(p -> toResponse(p, byCode)).toList();
    }

    @PreAuthorize(Roles.CAN_READ)
    public PlanResponse getPlan(String planCode) {
        Map<String, PlatformModule> byCode = modules.findAll().stream()
                .collect(Collectors.toMap(PlatformModule::getModuleCode, Function.identity()));
        return toResponse(findPlan(planCode), byCode);
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public PlanResponse createPlan(CreatePlanRequest request) {
        if (plans.existsByPlanCode(request.planCode())) {
            throw new ApiException.Conflict("PLAN_EXISTS", "Plan " + request.planCode() + " already exists");
        }
        SubscriptionPlan plan = plans.saveAndFlush(new SubscriptionPlan(request.planCode(), request.planName(), request.enabled()));
        publishPlan(plan, "SubscriptionPlanCreated");
        return new PlanResponse(plan.getPlanCode(), plan.getPlanName(), plan.isEnabled(), List.of());
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public PlanResponse updatePlan(String planCode, UpdatePlanRequest request) {
        SubscriptionPlan plan = findPlan(planCode);
        plan.update(request.planName(), request.enabled());
        publishPlan(plan, "SubscriptionPlanUpdated");
        return getPlanInternal(plan);
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public PlanResponse putPlanModule(String planCode, String moduleCode, JsonNode limits) {
        SubscriptionPlan plan = findPlan(planCode);
        PlatformModule module = findModule(moduleCode);
        if (limits != null && !limits.isNull() && !limits.isObject()) {
            throw new ApiException.BadRequest("INVALID_LIMITS", "limits must be a JSON object such as {\"maxFacilities\": 5}");
        }
        String limitsJson = limits == null || limits.isNull() ? null : json.write(limits);
        planModules.findById(new PlanModule.Key(plan.getId(), module.getModuleCode()))
                .ifPresentOrElse(pm -> pm.setLimitsJson(limitsJson),
                        () -> planModules.save(new PlanModule(plan.getId(), module.getModuleCode(), limitsJson)));
        publishPlan(plan, "SubscriptionPlanUpdated");
        return getPlanInternal(plan);
    }

    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public PlanResponse removePlanModule(String planCode, String moduleCode) {
        SubscriptionPlan plan = findPlan(planCode);
        PlanModule.Key key = new PlanModule.Key(plan.getId(), moduleCode);
        if (!planModules.existsById(key)) {
            throw new ApiException.NotFound("Plan module", planCode + "/" + moduleCode);
        }
        planModules.deleteById(key);
        publishPlan(plan, "SubscriptionPlanUpdated");
        return getPlanInternal(plan);
    }

    SubscriptionPlan findPlan(String planCode) {
        return plans.findByPlanCode(planCode).orElseThrow(() -> new ApiException.NotFound("Plan", planCode));
    }

    private PlatformModule findModule(String moduleCode) {
        return modules.findById(moduleCode).orElseThrow(() -> new ApiException.NotFound("Module", moduleCode));
    }

    private PlanResponse getPlanInternal(SubscriptionPlan plan) {
        Map<String, PlatformModule> byCode = modules.findAll().stream()
                .collect(Collectors.toMap(PlatformModule::getModuleCode, Function.identity()));
        return toResponse(plan, byCode);
    }

    private PlanResponse toResponse(SubscriptionPlan plan, Map<String, PlatformModule> byCode) {
        List<PlanModuleResponse> included = planModules.findByPlanIdOrderByModuleCode(plan.getId()).stream()
                .map(pm -> new PlanModuleResponse(pm.getModuleCode(),
                        byCode.containsKey(pm.getModuleCode()) ? byCode.get(pm.getModuleCode()).getModuleName() : pm.getModuleCode(),
                        json.read(pm.getLimitsJson())))
                .toList();
        return new PlanResponse(plan.getPlanCode(), plan.getPlanName(), plan.isEnabled(), included);
    }

    private void publishModule(PlatformModule m, String eventType) {
        outbox.append(null, "PlatformModule", m.getModuleCode(), 0, eventType,
                Map.of("moduleCode", m.getModuleCode(), "moduleName", m.getModuleName(), "enabled", m.isEnabled()));
    }

    private void publishPlan(SubscriptionPlan p, String eventType) {
        outbox.append(null, "SubscriptionPlan", p.getPlanCode(), 0, eventType,
                Map.of("planCode", p.getPlanCode(), "planName", p.getPlanName(), "enabled", p.isEnabled()));
    }
}
