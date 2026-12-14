package com.rollingstone.scm.platform.catalog;

import java.net.URI;
import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.platform.catalog.CatalogDtos.CreateModuleRequest;
import com.rollingstone.scm.platform.catalog.CatalogDtos.CreatePlanRequest;
import com.rollingstone.scm.platform.catalog.CatalogDtos.ModuleResponse;
import com.rollingstone.scm.platform.catalog.CatalogDtos.PlanModuleRequest;
import com.rollingstone.scm.platform.catalog.CatalogDtos.PlanResponse;
import com.rollingstone.scm.platform.catalog.CatalogDtos.UpdateModuleRequest;
import com.rollingstone.scm.platform.catalog.CatalogDtos.UpdatePlanRequest;

import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Catalog", description = "Platform modules and subscription plans")
public class CatalogController {

    private final CatalogService catalog;

    public CatalogController(CatalogService catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/modules")
    public List<ModuleResponse> modules() {
        return catalog.listModules();
    }

    @GetMapping("/modules/{moduleCode}")
    public ModuleResponse module(@PathVariable String moduleCode) {
        return catalog.getModule(moduleCode);
    }

    @PostMapping("/modules")
    public ResponseEntity<ModuleResponse> createModule(@Valid @RequestBody CreateModuleRequest request) {
        ModuleResponse created = catalog.createModule(request);
        return ResponseEntity.created(URI.create("/api/v1/modules/" + created.moduleCode())).body(created);
    }

    @PutMapping("/modules/{moduleCode}")
    public ModuleResponse updateModule(@PathVariable String moduleCode, @Valid @RequestBody UpdateModuleRequest request) {
        return catalog.updateModule(moduleCode, request);
    }

    @GetMapping("/plans")
    public List<PlanResponse> plans() {
        return catalog.listPlans();
    }

    @GetMapping("/plans/{planCode}")
    public PlanResponse plan(@PathVariable String planCode) {
        return catalog.getPlan(planCode);
    }

    @PostMapping("/plans")
    public ResponseEntity<PlanResponse> createPlan(@Valid @RequestBody CreatePlanRequest request) {
        PlanResponse created = catalog.createPlan(request);
        return ResponseEntity.created(URI.create("/api/v1/plans/" + created.planCode())).body(created);
    }

    @PutMapping("/plans/{planCode}")
    public PlanResponse updatePlan(@PathVariable String planCode, @Valid @RequestBody UpdatePlanRequest request) {
        return catalog.updatePlan(planCode, request);
    }

    @PutMapping("/plans/{planCode}/modules/{moduleCode}")
    public PlanResponse putPlanModule(@PathVariable String planCode, @PathVariable String moduleCode,
                                      @RequestBody(required = false) PlanModuleRequest request) {
        return catalog.putPlanModule(planCode, moduleCode, request == null ? null : request.limits());
    }

    @DeleteMapping("/plans/{planCode}/modules/{moduleCode}")
    public PlanResponse removePlanModule(@PathVariable String planCode, @PathVariable String moduleCode) {
        return catalog.removePlanModule(planCode, moduleCode);
    }
}
