package com.rollingstone.scm.platform.catalog;

import java.io.Serializable;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

/** A module included in a plan, with the plan's default limits (e.g. {"maxFacilities": 5}). */
@Entity
@Table(name = "plan_module")
@IdClass(PlanModule.Key.class)
public class PlanModule {

    @Id
    @Column(name = "plan_id")
    private Long planId;

    @Id
    @Column(name = "module_code", length = 64)
    private String moduleCode;

    @Column(name = "limits_json", columnDefinition = "json")
    private String limitsJson;

    protected PlanModule() {
    }

    public PlanModule(Long planId, String moduleCode, String limitsJson) {
        this.planId = planId;
        this.moduleCode = moduleCode;
        this.limitsJson = limitsJson;
    }

    public void setLimitsJson(String limitsJson) {
        this.limitsJson = limitsJson;
    }

    public Long getPlanId() { return planId; }
    public String getModuleCode() { return moduleCode; }
    public String getLimitsJson() { return limitsJson; }

    public static class Key implements Serializable {
        private Long planId;
        private String moduleCode;

        protected Key() {
        }

        public Key(Long planId, String moduleCode) {
            this.planId = planId;
            this.moduleCode = moduleCode;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(planId, k.planId) && Objects.equals(moduleCode, k.moduleCode);
        }

        @Override
        public int hashCode() {
            return Objects.hash(planId, moduleCode);
        }
    }
}
