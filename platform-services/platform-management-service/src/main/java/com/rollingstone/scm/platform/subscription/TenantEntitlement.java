package com.rollingstone.scm.platform.subscription;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * Whether a tenant may use a module, from when to when, with which limits (SaaS-003). The plan proposes
 * entitlements; the entitlement row is what other services (and the gateway) enforce.
 */
@Entity
@Table(name = "tenant_entitlement")
@IdClass(TenantEntitlement.Key.class)
public class TenantEntitlement {

    @Id
    @Column(name = "tenant_id")
    private Long tenantId;

    @Id
    @Column(name = "module_code", length = 64)
    private String moduleCode;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "valid_from", nullable = false)
    private Instant validFrom;

    @Column(name = "valid_until")
    private Instant validUntil;

    @Column(name = "limits_json", columnDefinition = "json")
    private String limitsJson;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    protected TenantEntitlement() {
    }

    public TenantEntitlement(Long tenantId, String moduleCode, boolean enabled, Instant validFrom, Instant validUntil,
                             String limitsJson) {
        this.tenantId = tenantId;
        this.moduleCode = moduleCode;
        this.enabled = enabled;
        this.validFrom = validFrom;
        this.validUntil = validUntil;
        this.limitsJson = limitsJson;
    }

    public void update(boolean enabled, Instant validFrom, Instant validUntil, String limitsJson) {
        this.enabled = enabled;
        this.validFrom = validFrom;
        this.validUntil = validUntil;
        this.limitsJson = limitsJson;
    }

    public void disable() {
        this.enabled = false;
    }

    public Long getTenantId() { return tenantId; }
    public String getModuleCode() { return moduleCode; }
    public boolean isEnabled() { return enabled; }
    public Instant getValidFrom() { return validFrom; }
    public Instant getValidUntil() { return validUntil; }
    public String getLimitsJson() { return limitsJson; }
    public Long getRowVersion() { return rowVersion; }

    public static class Key implements Serializable {
        private Long tenantId;
        private String moduleCode;

        protected Key() {
        }

        public Key(Long tenantId, String moduleCode) {
            this.tenantId = tenantId;
            this.moduleCode = moduleCode;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(tenantId, k.tenantId) && Objects.equals(moduleCode, k.moduleCode);
        }

        @Override
        public int hashCode() {
            return Objects.hash(tenantId, moduleCode);
        }
    }
}
