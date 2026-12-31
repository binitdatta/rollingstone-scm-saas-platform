package com.rollingstone.scm.audit.event;

import java.util.Collection;
import java.util.List;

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

import com.rollingstone.scm.audit.event.AuditTypes.ChangeOperation;

/** Field-level change of one entity (n per audit event). Values are redacted before they are stored. */
@Entity
@Immutable
@Table(name = "audit_data_change")
public class AuditDataChange {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "change_id")
    private Long changeId;

    @Column(name = "audit_id", nullable = false)
    private Long auditId;

    @Column(name = "entity_type", nullable = false, length = 128)
    private String entityType;

    @Column(name = "entity_id", nullable = false, length = 255)
    private String entityId;

    @Enumerated(EnumType.STRING)
    @Column(name = "operation", nullable = false)
    private ChangeOperation operation;

    @Column(name = "changed_fields", columnDefinition = "json")
    private String changedFields;

    @Column(name = "before_redacted", columnDefinition = "json")
    private String beforeRedacted;

    @Column(name = "after_redacted", columnDefinition = "json")
    private String afterRedacted;

    protected AuditDataChange() {
    }

    public AuditDataChange(Long auditId, AuditRecord.DataChange c, String changedFields, String before, String after) {
        this.auditId = auditId;
        this.entityType = c.entityType();
        this.entityId = c.entityId();
        this.operation = c.operation();
        this.changedFields = changedFields;
        this.beforeRedacted = before;
        this.afterRedacted = after;
    }

    public Long getChangeId() { return changeId; }
    public Long getAuditId() { return auditId; }
    public String getEntityType() { return entityType; }
    public String getEntityId() { return entityId; }
    public ChangeOperation getOperation() { return operation; }
    public String getChangedFields() { return changedFields; }
    public String getBeforeRedacted() { return beforeRedacted; }
    public String getAfterRedacted() { return afterRedacted; }

    public interface Repository extends JpaRepository<AuditDataChange, Long> {
        List<AuditDataChange> findByAuditIdInOrderByChangeIdAsc(Collection<Long> auditIds);
    }
}
