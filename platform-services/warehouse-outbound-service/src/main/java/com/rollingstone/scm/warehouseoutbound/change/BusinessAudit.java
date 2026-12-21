package com.rollingstone.scm.warehouseoutbound.change;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * The record's own change history, written in the same transaction as the change: who, what operation, which fields
 * (old and new values) and the correlation id. Answers "who changed USD's minor units and when" without leaving the
 * service; audit-service holds the tamper-evident copy.
 */
@Entity
@Table(name = "business_audit")
public class BusinessAudit {

    public enum Operation { CREATE, UPDATE, DEACTIVATE, APPROVE, REJECT, DELETE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "audit_id")
    private Long auditId;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "entity_type", nullable = false, length = 64)
    private String entityType;

    @Column(name = "entity_id", nullable = false)
    private Long entityId;

    @Enumerated(EnumType.STRING)
    @Column(name = "operation", nullable = false)
    private Operation operation;

    @Column(name = "actor_subject", nullable = false, length = 255)
    private String actorSubject;

    @Column(name = "correlation_id", nullable = false, length = 64)
    private String correlationId;

    @Column(name = "changed_fields", columnDefinition = "json")
    private String changedFields;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    protected BusinessAudit() {
    }

    public BusinessAudit(String tenantId, String entityType, Long entityId, Operation operation, String actorSubject,
                         String correlationId, String changedFields, Instant occurredAt) {
        this.tenantId = tenantId;
        this.entityType = entityType;
        this.entityId = entityId;
        this.operation = operation;
        this.actorSubject = actorSubject;
        this.correlationId = correlationId;
        this.changedFields = changedFields;
        this.occurredAt = occurredAt;
    }

    public Long getAuditId() { return auditId; }
    public String getTenantId() { return tenantId; }
    public String getEntityType() { return entityType; }
    public Long getEntityId() { return entityId; }
    public Operation getOperation() { return operation; }
    public String getActorSubject() { return actorSubject; }
    public String getCorrelationId() { return correlationId; }
    public String getChangedFields() { return changedFields; }
    public Instant getOccurredAt() { return occurredAt; }

    public interface Repository extends JpaRepository<BusinessAudit, Long> {
        List<BusinessAudit> findByTenantIdAndEntityTypeAndEntityIdOrderByOccurredAtDescAuditIdDesc(String tenantId, String entityType,
                                                                                                    Long entityId);

        List<BusinessAudit> findByTenantIdOrderByOccurredAtDescAuditIdDesc(String tenantId, Pageable pageable);
    }
}
