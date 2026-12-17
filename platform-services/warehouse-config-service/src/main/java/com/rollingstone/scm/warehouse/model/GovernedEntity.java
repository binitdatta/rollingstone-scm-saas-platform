package com.rollingstone.scm.warehouse.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.Version;

/**
 * Columns every warehouse configuration table shares: tenant, surrogate id, life cycle status, optimistic-lock version and
 * who/when. The primary key in MySQL is (tenant_id, id) and id is also unique on its own, so JPA maps id alone.
 *
 * <p>Life cycle: DRAFT -(approve)-> ACTIVE -(deactivate)-> INACTIVE -(reactivate)-> ACTIVE; DRAFT or INACTIVE
 * -(archive)-> ARCHIVED, which is final. Only ACTIVE rows are valid references for other services.</p>
 */
@MappedSuperclass
public abstract class GovernedEntity {

    public enum Lifecycle { ACTIVE, INACTIVE, DRAFT, ARCHIVED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "tenant_id", nullable = false, updatable = false, length = 64)
    private String tenantId;

    @Enumerated(EnumType.STRING)
    @Column(name = "lifecycle_status", nullable = false)
    private Lifecycle lifecycleStatus;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "created_by", nullable = false, updatable = false)
    private String createdBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "updated_by", nullable = false)
    private String updatedBy;

    protected GovernedEntity() {
    }

    protected GovernedEntity(String tenantId) {
        this.tenantId = tenantId;
    }

    /** Called once before the first save. */
    public void initialize(Lifecycle status, String who, Instant now) {
        this.lifecycleStatus = status;
        this.createdBy = who;
        this.createdAt = now;
        this.updatedBy = who;
        this.updatedAt = now;
    }

    /** Records who changed the content. The four-eyes rule compares the approver with this person. */
    public void touch(String who, Instant now) {
        this.updatedBy = who;
        this.updatedAt = now;
    }

    public void changeStatus(Lifecycle status, Instant now) {
        this.lifecycleStatus = status;
        this.updatedAt = now;
    }

    public Long getId() { return id; }
    public String getTenantId() { return tenantId; }
    public Lifecycle getLifecycleStatus() { return lifecycleStatus; }
    public boolean isActive() { return lifecycleStatus == Lifecycle.ACTIVE; }
    public Instant getCreatedAt() { return createdAt; }
    public String getCreatedBy() { return createdBy; }
    public Instant getUpdatedAt() { return updatedAt; }
    public String getUpdatedBy() { return updatedBy; }

    /** Not a bean getter on purpose: Spring Data reads the version field itself to tell new rows (null) from existing ones. */
    public long version() { return rowVersion == null ? 0 : rowVersion; }
}
