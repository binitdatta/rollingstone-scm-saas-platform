package com.rollingstone.scm.platform.settings;

import java.io.Serializable;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/** Controlled activation of a capability for one tenant (SHR-014), e.g. {@code wms.waveless-fulfillment}. */
@Entity
@Table(name = "tenant_feature_flag")
@IdClass(TenantFeatureFlag.Key.class)
public class TenantFeatureFlag {

    @Id
    @Column(name = "tenant_id")
    private Long tenantId;

    @Id
    @Column(name = "feature_code", length = 128)
    private String featureCode;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "configuration", columnDefinition = "json")
    private String configuration;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    protected TenantFeatureFlag() {
    }

    public TenantFeatureFlag(Long tenantId, String featureCode, boolean enabled, String configuration) {
        this.tenantId = tenantId;
        this.featureCode = featureCode;
        this.enabled = enabled;
        this.configuration = configuration;
    }

    public void update(boolean enabled, String configuration) {
        this.enabled = enabled;
        this.configuration = configuration;
    }

    public Long getTenantId() { return tenantId; }
    public String getFeatureCode() { return featureCode; }
    public boolean isEnabled() { return enabled; }
    public String getConfiguration() { return configuration; }
    public Long getRowVersion() { return rowVersion; }

    public static class Key implements Serializable {
        private Long tenantId;
        private String featureCode;

        protected Key() {
        }

        public Key(Long tenantId, String featureCode) {
            this.tenantId = tenantId;
            this.featureCode = featureCode;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(tenantId, k.tenantId) && Objects.equals(featureCode, k.featureCode);
        }

        @Override
        public int hashCode() {
            return Objects.hash(tenantId, featureCode);
        }
    }
}
