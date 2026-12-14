package com.rollingstone.scm.platform.settings;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

/**
 * Tenant application setting as a JSON value (SaaS-002), e.g. {@code inventory.rotation = "FEFO"}.
 * "Configuration over tenant code forks" (spec §42): customers differ by data, never by code branches.
 */
@Entity
@Table(name = "tenant_configuration")
@IdClass(TenantConfiguration.Key.class)
public class TenantConfiguration {

    @Id
    @Column(name = "tenant_id")
    private Long tenantId;

    @Id
    @Column(name = "configuration_key", length = 128)
    private String configurationKey;

    @Column(name = "configuration_value", nullable = false, columnDefinition = "json")
    private String configurationValue;

    @Column(name = "description", length = 500)
    private String description;

    @Column(name = "updated_by", nullable = false, length = 255)
    private String updatedBy;

    @Generated(event = {EventType.INSERT, EventType.UPDATE})
    @Column(name = "updated_at", insertable = false, updatable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    protected TenantConfiguration() {
    }

    public TenantConfiguration(Long tenantId, String configurationKey, String configurationValue, String description,
                               String updatedBy) {
        this.tenantId = tenantId;
        this.configurationKey = configurationKey;
        this.configurationValue = configurationValue;
        this.description = description;
        this.updatedBy = updatedBy;
    }

    public void update(String configurationValue, String description, String updatedBy) {
        this.configurationValue = configurationValue;
        this.description = description;
        this.updatedBy = updatedBy;
    }

    public Long getTenantId() { return tenantId; }
    public String getConfigurationKey() { return configurationKey; }
    public String getConfigurationValue() { return configurationValue; }
    public String getDescription() { return description; }
    public String getUpdatedBy() { return updatedBy; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getRowVersion() { return rowVersion; }

    public static class Key implements Serializable {
        private Long tenantId;
        private String configurationKey;

        protected Key() {
        }

        public Key(Long tenantId, String configurationKey) {
            this.tenantId = tenantId;
            this.configurationKey = configurationKey;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(tenantId, k.tenantId)
                    && Objects.equals(configurationKey, k.configurationKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(tenantId, configurationKey);
        }
    }
}
