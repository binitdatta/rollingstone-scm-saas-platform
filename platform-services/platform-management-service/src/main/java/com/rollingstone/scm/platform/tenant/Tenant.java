package com.rollingstone.scm.platform.tenant;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

import com.rollingstone.scm.platform.common.error.ApiException;

/**
 * A SaaS customer (MDM-001 / SaaS-001, SaaS-010). The aggregate root of this service.
 *
 * <p>Two identifiers: {@code tenant_id} is an internal auto-increment key used only for joins inside this schema;
 * {@code public_id} (UUID) is the identifier the outside world sees - in URLs, tokens ({@code tenant_id} claim),
 * Kafka events and every other service's tables. Internal keys never leave the service: they are guessable and tie
 * other systems to this database.</p>
 *
 * <pre>
 *   PENDING ──provision──▶ PROVISIONING ──success──▶ ACTIVE ◀──resume── SUSPENDED
 *      ▲                        │                      │  └──suspend──────▲
 *      │                        └──failure──▶ FAILED ──┘ (retry provision)
 *   ACTIVE / SUSPENDED / FAILED ──decommission──▶ DECOMMISSIONED (terminal)
 * </pre>
 */
@Entity
@Table(name = "tenant")
public class Tenant {

    public enum Status { PENDING, PROVISIONING, ACTIVE, SUSPENDED, DECOMMISSIONED, FAILED }

    public enum IsolationMode { SHARED, DEDICATED_DATABASE, DEDICATED_INFRASTRUCTURE }

    private static final Map<Status, Set<Status>> TRANSITIONS = Map.of(
            Status.PENDING, EnumSet.of(Status.PROVISIONING),
            Status.PROVISIONING, EnumSet.of(Status.ACTIVE, Status.FAILED),
            Status.FAILED, EnumSet.of(Status.PROVISIONING, Status.DECOMMISSIONED),
            Status.ACTIVE, EnumSet.of(Status.SUSPENDED, Status.DECOMMISSIONED),
            Status.SUSPENDED, EnumSet.of(Status.ACTIVE, Status.DECOMMISSIONED),
            Status.DECOMMISSIONED, EnumSet.noneOf(Status.class));

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "tenant_id")
    private Long id;

    @Column(name = "public_id", nullable = false, updatable = false, columnDefinition = "char(36)", length = 36)
    private String publicId;

    @Column(name = "tenant_code", nullable = false, updatable = false, length = 64)
    private String tenantCode;

    @Column(name = "tenant_name", nullable = false, length = 200)
    private String tenantName;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "isolation_mode", nullable = false)
    private IsolationMode isolationMode;

    @Column(name = "default_locale", nullable = false, length = 20)
    private String defaultLocale;

    @Column(name = "default_currency", nullable = false, columnDefinition = "char(3)", length = 3)
    private String defaultCurrency;

    @Column(name = "time_zone", nullable = false, length = 64)
    private String timeZone;

    @Generated(event = EventType.INSERT)
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    @Generated(event = {EventType.INSERT, EventType.UPDATE})
    @Column(name = "updated_at", insertable = false, updatable = false)
    private Instant updatedAt;

    @Column(name = "created_by", nullable = false, updatable = false, length = 255)
    private String createdBy;

    @Column(name = "updated_by", length = 255)
    private String updatedBy;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    protected Tenant() {
    }

    public Tenant(String publicId, String tenantCode, String tenantName, IsolationMode isolationMode, String defaultLocale,
                  String defaultCurrency, String timeZone, String createdBy) {
        this.publicId = publicId;
        this.tenantCode = tenantCode;
        this.tenantName = tenantName;
        this.isolationMode = isolationMode;
        this.defaultLocale = defaultLocale;
        this.defaultCurrency = defaultCurrency;
        this.timeZone = timeZone;
        this.createdBy = createdBy;
        this.status = Status.PENDING;
    }

    public void updateProfile(String tenantName, IsolationMode isolationMode, String defaultLocale, String defaultCurrency,
                              String timeZone, String updatedBy) {
        if (status == Status.DECOMMISSIONED) {
            throw new ApiException.BusinessRule("TENANT_DECOMMISSIONED", "A decommissioned tenant cannot be changed");
        }
        if (isolationMode != this.isolationMode && status != Status.PENDING && status != Status.FAILED) {
            throw new ApiException.BusinessRule("ISOLATION_MODE_LOCKED",
                    "Isolation mode can only change before the tenant is provisioned; moving live data needs a migration project");
        }
        this.tenantName = tenantName;
        this.isolationMode = isolationMode;
        this.defaultLocale = defaultLocale;
        this.defaultCurrency = defaultCurrency;
        this.timeZone = timeZone;
        this.updatedBy = updatedBy;
    }

    /** Applies a lifecycle transition, rejecting anything the state machine does not allow. */
    public void transitionTo(Status target, String actor) {
        if (!TRANSITIONS.get(status).contains(target)) {
            throw new ApiException.BusinessRule("INVALID_TENANT_TRANSITION",
                    "Tenant " + tenantCode + " cannot move from " + status + " to " + target);
        }
        this.status = target;
        this.updatedBy = actor;
    }

    public boolean canTransitionTo(Status target) {
        return TRANSITIONS.get(status).contains(target);
    }

    public Long getId() { return id; }
    public String getPublicId() { return publicId; }
    public String getTenantCode() { return tenantCode; }
    public String getTenantName() { return tenantName; }
    public Status getStatus() { return status; }
    public IsolationMode getIsolationMode() { return isolationMode; }
    public String getDefaultLocale() { return defaultLocale; }
    public String getDefaultCurrency() { return defaultCurrency; }
    public String getTimeZone() { return timeZone; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public String getCreatedBy() { return createdBy; }
    public String getUpdatedBy() { return updatedBy; }
    public Long getRowVersion() { return rowVersion; }
}
