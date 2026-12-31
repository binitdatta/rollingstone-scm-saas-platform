package com.rollingstone.scm.warehouseoutbound.model;

import java.io.Serializable;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import com.fasterxml.jackson.annotation.JsonIgnore;

import org.springframework.data.domain.Persistable;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Cross-reference to the same record in an external system ("SAP calls this currency 'USD1'"). Integration code
 * resolves incoming ids with it instead of keeping private mapping tables. The entity reference is polymorphic
 * (entity_type + entity_id), so the service checks that the record exists in the tenant before saving.
 */
@Entity
@Table(name = "external_identifier")
@IdClass(ExternalIdentifier.Key.class)
public class ExternalIdentifier implements Persistable<ExternalIdentifier.Key> {

    @Id
    @Column(name = "tenant_id", length = 64)
    private String tenantId;

    @Id
    @Column(name = "entity_type", length = 64)
    private String entityType;

    @Id
    @Column(name = "source_system", length = 64)
    private String sourceSystem;

    @Id
    @Column(name = "external_id", length = 191)
    private String externalId;

    @Column(name = "entity_id", nullable = false)
    private Long entityId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** True until it is in the database: then save() inserts, and of two that arrive together the primary key refuses the second. */
    @Transient
    private boolean fresh = true;

    protected ExternalIdentifier() {
    }

    @Override
    @JsonIgnore
    public Key getId() { return new Key(tenantId, entityType, sourceSystem, externalId); }

    @Override
    @JsonIgnore
    public boolean isNew() { return fresh; }

    @PostLoad
    @PostPersist
    void stored() { fresh = false; }

    public ExternalIdentifier(String tenantId, String entityType, Long entityId, String sourceSystem, String externalId, Instant now) {
        this.tenantId = tenantId;
        this.entityType = entityType;
        this.entityId = entityId;
        this.sourceSystem = sourceSystem;
        this.externalId = externalId;
        this.createdAt = now;
    }

    public String getTenantId() { return tenantId; }
    public String getEntityType() { return entityType; }
    public Long getEntityId() { return entityId; }
    public String getSourceSystem() { return sourceSystem; }
    public String getExternalId() { return externalId; }
    public Instant getCreatedAt() { return createdAt; }

    public static class Key implements Serializable {
        private String tenantId;
        private String entityType;
        private String sourceSystem;
        private String externalId;

        protected Key() {
        }

        public Key(String tenantId, String entityType, String sourceSystem, String externalId) {
            this.tenantId = tenantId;
            this.entityType = entityType;
            this.sourceSystem = sourceSystem;
            this.externalId = externalId;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(tenantId, k.tenantId) && Objects.equals(entityType, k.entityType)
                    && Objects.equals(sourceSystem, k.sourceSystem) && Objects.equals(externalId, k.externalId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(tenantId, entityType, sourceSystem, externalId);
        }
    }

    public interface Repository extends JpaRepository<ExternalIdentifier, Key> {
        List<ExternalIdentifier> findByTenantIdAndEntityTypeAndEntityIdOrderBySourceSystem(String tenantId, String entityType, Long entityId);
    }
}
