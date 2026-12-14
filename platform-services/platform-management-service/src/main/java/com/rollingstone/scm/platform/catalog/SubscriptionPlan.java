package com.rollingstone.scm.platform.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Commercial plan (SaaS-006), e.g. ESSENTIALS, PROFESSIONAL, ENTERPRISE. */
@Entity
@Table(name = "subscription_plan")
public class SubscriptionPlan {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "plan_id")
    private Long id;

    @Column(name = "plan_code", nullable = false, updatable = false, length = 64)
    private String planCode;

    @Column(name = "plan_name", nullable = false, length = 150)
    private String planName;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    protected SubscriptionPlan() {
    }

    public SubscriptionPlan(String planCode, String planName, boolean enabled) {
        this.planCode = planCode;
        this.planName = planName;
        this.enabled = enabled;
    }

    public void update(String planName, boolean enabled) {
        this.planName = planName;
        this.enabled = enabled;
    }

    public Long getId() { return id; }
    public String getPlanCode() { return planCode; }
    public String getPlanName() { return planName; }
    public boolean isEnabled() { return enabled; }
}
