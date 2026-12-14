package com.rollingstone.scm.platform.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A sellable product area of the platform, e.g. WMS_INBOUND, OMS, TMS, AI_AGENTS. Platform-wide reference data. */
@Entity
@Table(name = "platform_module")
public class PlatformModule {

    @Id
    @Column(name = "module_code", length = 64)
    private String moduleCode;

    @Column(name = "module_name", nullable = false, length = 150)
    private String moduleName;

    @Column(name = "description", length = 1000)
    private String description;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    protected PlatformModule() {
    }

    public PlatformModule(String moduleCode, String moduleName, String description, boolean enabled) {
        this.moduleCode = moduleCode;
        this.moduleName = moduleName;
        this.description = description;
        this.enabled = enabled;
    }

    public void update(String moduleName, String description, boolean enabled) {
        this.moduleName = moduleName;
        this.description = description;
        this.enabled = enabled;
    }

    public String getModuleCode() { return moduleCode; }
    public String getModuleName() { return moduleName; }
    public String getDescription() { return description; }
    public boolean isEnabled() { return enabled; }
}
