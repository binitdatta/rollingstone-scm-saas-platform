package com.rollingstone.scm.audit.event;

import java.time.Instant;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import com.rollingstone.scm.audit.event.AuditTypes.ActorType;
import com.rollingstone.scm.audit.event.AuditTypes.Category;
import com.rollingstone.scm.audit.event.AuditTypes.Classification;
import com.rollingstone.scm.audit.event.AuditTypes.Outcome;
import com.rollingstone.scm.audit.event.AuditTypes.Severity;

/**
 * One row of {@code audit_event}. {@link Immutable}: Hibernate never issues an UPDATE for it, and the database
 * triggers of migration V2 reject UPDATE and DELETE from any client.
 */
@Entity
@Immutable
@Table(name = "audit_event")
public class AuditEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "audit_id")
    private Long auditId;

    @Column(name = "event_id", nullable = false, columnDefinition = "char(36)", length = 36)
    private String eventId;

    @Column(name = "tenant_id", columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_category", nullable = false)
    private Category category;

    @Column(name = "event_type", nullable = false, length = 128)
    private String eventType;

    @Column(name = "schema_version", nullable = false, columnDefinition = "smallint unsigned")
    private Integer schemaVersion;

    @Column(name = "source_service", nullable = false, length = 128)
    private String sourceService;

    @Column(name = "source_instance", length = 128)
    private String sourceInstance;

    @Column(name = "environment", nullable = false, length = 32)
    private String environment;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_type", nullable = false)
    private ActorType actorType;

    @Column(name = "actor_issuer", length = 768)
    private String actorIssuer;

    @Column(name = "actor_subject", length = 255)
    private String actorSubject;

    @Column(name = "actor_client_id", length = 255)
    private String actorClientId;

    @Column(name = "action_name", nullable = false, length = 128)
    private String actionName;

    @Column(name = "resource_type", length = 128)
    private String resourceType;

    @Column(name = "resource_id", length = 255)
    private String resourceId;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", nullable = false)
    private Outcome outcome;

    @Enumerated(EnumType.STRING)
    @Column(name = "severity", nullable = false)
    private Severity severity;

    @Column(name = "reason_code", length = 128)
    private String reasonCode;

    @Column(name = "correlation_id", length = 128)
    private String correlationId;

    @Column(name = "trace_id", columnDefinition = "char(32)", length = 32)
    private String traceId;

    @Column(name = "span_id", columnDefinition = "char(16)", length = 16)
    private String spanId;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Column(name = "metadata", columnDefinition = "json")
    private String metadata;

    @Column(name = "payload_sha256", columnDefinition = "binary(32)", length = 32)
    private byte[] payloadSha256;

    @Enumerated(EnumType.STRING)
    @Column(name = "data_classification", nullable = false)
    private Classification dataClassification;

    protected AuditEvent() {
    }

    public AuditEvent(AuditRecord r, String canonicalMetadata, byte[] payloadSha256, Instant receivedAt) {
        this.eventId = r.eventId();
        this.tenantId = r.tenantId();
        this.category = r.category();
        this.eventType = r.eventType();
        this.schemaVersion = r.schemaVersion();
        this.sourceService = r.sourceService();
        this.sourceInstance = r.sourceInstance();
        this.environment = r.environment();
        this.actorType = r.actorType();
        this.actorIssuer = r.actorIssuer();
        this.actorSubject = r.actorSubject();
        this.actorClientId = r.actorClientId();
        this.actionName = r.actionName();
        this.resourceType = r.resourceType();
        this.resourceId = r.resourceId();
        this.outcome = r.outcome();
        this.severity = r.severity();
        this.reasonCode = r.reasonCode();
        this.correlationId = r.correlationId();
        this.traceId = r.traceId();
        this.spanId = r.spanId();
        this.occurredAt = AuditRecordHasher.micros(r.occurredAt());
        this.receivedAt = AuditRecordHasher.micros(receivedAt);
        this.metadata = canonicalMetadata;
        this.payloadSha256 = payloadSha256;
        this.dataClassification = r.dataClassification();
    }

    public Long getAuditId() { return auditId; }
    public String getEventId() { return eventId; }
    public String getTenantId() { return tenantId; }
    public Category getCategory() { return category; }
    public String getEventType() { return eventType; }
    public Integer getSchemaVersion() { return schemaVersion; }
    public String getSourceService() { return sourceService; }
    public String getSourceInstance() { return sourceInstance; }
    public String getEnvironment() { return environment; }
    public ActorType getActorType() { return actorType; }
    public String getActorIssuer() { return actorIssuer; }
    public String getActorSubject() { return actorSubject; }
    public String getActorClientId() { return actorClientId; }
    public String getActionName() { return actionName; }
    public String getResourceType() { return resourceType; }
    public String getResourceId() { return resourceId; }
    public Outcome getOutcome() { return outcome; }
    public Severity getSeverity() { return severity; }
    public String getReasonCode() { return reasonCode; }
    public String getCorrelationId() { return correlationId; }
    public String getTraceId() { return traceId; }
    public String getSpanId() { return spanId; }
    public Instant getOccurredAt() { return occurredAt; }
    public Instant getReceivedAt() { return receivedAt; }
    public String getMetadata() { return metadata; }
    public byte[] getPayloadSha256() { return payloadSha256; }
    public Classification getDataClassification() { return dataClassification; }

    public interface Repository extends JpaRepository<AuditEvent, Long>, JpaSpecificationExecutor<AuditEvent> {
        Optional<AuditEvent> findByEventId(String eventId);

        boolean existsByEventId(String eventId);
    }
}
