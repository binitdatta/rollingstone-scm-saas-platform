package com.rollingstone.scm.platform.catalog;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import tools.jackson.databind.JsonNode;

public final class CatalogDtos {

    private CatalogDtos() {
    }

    public static final String MODULE_CODE = "^[A-Z][A-Z0-9_]{1,63}$";

    public record CreateModuleRequest(
            @NotBlank @Pattern(regexp = MODULE_CODE, message = "must be upper-case letters, digits and '_'") String moduleCode,
            @NotBlank @Size(max = 150) String moduleName,
            @Size(max = 1000) String description,
            @NotNull Boolean enabled) {
    }

    public record UpdateModuleRequest(@NotBlank @Size(max = 150) String moduleName, @Size(max = 1000) String description,
                                      @NotNull Boolean enabled) {
    }

    public record ModuleResponse(String moduleCode, String moduleName, String description, boolean enabled) {
        static ModuleResponse of(PlatformModule m) {
            return new ModuleResponse(m.getModuleCode(), m.getModuleName(), m.getDescription(), m.isEnabled());
        }
    }

    public record CreatePlanRequest(
            @NotBlank @Pattern(regexp = MODULE_CODE, message = "must be upper-case letters, digits and '_'") String planCode,
            @NotBlank @Size(max = 150) String planName,
            @NotNull Boolean enabled) {
    }

    public record UpdatePlanRequest(@NotBlank @Size(max = 150) String planName, @NotNull Boolean enabled) {
    }

    /** Body of PUT /plans/{plan}/modules/{module}: the plan's default limits for that module (any JSON object). */
    public record PlanModuleRequest(JsonNode limits) {
    }

    public record PlanModuleResponse(String moduleCode, String moduleName, JsonNode limits) {
    }

    public record PlanResponse(String planCode, String planName, boolean enabled, List<PlanModuleResponse> modules) {
    }
}
