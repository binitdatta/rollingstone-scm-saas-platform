package com.rollingstone.scm.audit.event;

import java.math.BigDecimal;
import java.util.HexFormat;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;
import org.springframework.data.jpa.repository.JpaRepository;

import com.rollingstone.scm.audit.event.AuditTypes.ApprovalStatus;

/** AI agent execution detail (AIG-010, 1:1). Prompts and responses are stored only as hashes. */
@Entity
@Immutable
@Table(name = "audit_ai_detail")
public class AuditAiDetail {

    @Id
    @Column(name = "audit_id")
    private Long auditId;

    @Column(name = "agent_id", nullable = false, length = 128)
    private String agentId;

    @Column(name = "execution_id", nullable = false, length = 128)
    private String executionId;

    @Column(name = "parent_execution_id", length = 128)
    private String parentExecutionId;

    @Column(name = "model_provider", length = 64)
    private String modelProvider;

    @Column(name = "model_name", length = 128)
    private String modelName;

    @Column(name = "model_version", length = 128)
    private String modelVersion;

    @Column(name = "tool_name", length = 128)
    private String toolName;

    @Column(name = "prompt_template_id", length = 128)
    private String promptTemplateId;

    @Column(name = "prompt_hash", columnDefinition = "binary(32)", length = 32)
    private byte[] promptHash;

    @Column(name = "response_hash", columnDefinition = "binary(32)", length = 32)
    private byte[] responseHash;

    @Column(name = "input_tokens")
    private Long inputTokens;

    @Column(name = "output_tokens")
    private Long outputTokens;

    @Column(name = "estimated_cost", precision = 18, scale = 8)
    private BigDecimal estimatedCost;

    @Column(name = "currency", columnDefinition = "char(3)", length = 3)
    private String currency;

    @Column(name = "approval_required", nullable = false)
    private boolean approvalRequired;

    @Column(name = "approval_id", length = 128)
    private String approvalId;

    @Enumerated(EnumType.STRING)
    @Column(name = "approval_status", nullable = false)
    private ApprovalStatus approvalStatus;

    protected AuditAiDetail() {
    }

    public AuditAiDetail(Long auditId, AuditRecord.AiDetail a) {
        this.auditId = auditId;
        this.agentId = a.agentId();
        this.executionId = a.executionId();
        this.parentExecutionId = a.parentExecutionId();
        this.modelProvider = a.modelProvider();
        this.modelName = a.modelName();
        this.modelVersion = a.modelVersion();
        this.toolName = a.toolName();
        this.promptTemplateId = a.promptTemplateId();
        this.promptHash = a.promptHash() == null ? null : HexFormat.of().parseHex(a.promptHash());
        this.responseHash = a.responseHash() == null ? null : HexFormat.of().parseHex(a.responseHash());
        this.inputTokens = a.inputTokens();
        this.outputTokens = a.outputTokens();
        this.estimatedCost = a.estimatedCost();
        this.currency = a.currency();
        this.approvalRequired = a.approvalRequired();
        this.approvalId = a.approvalId();
        this.approvalStatus = a.approvalStatus();
    }

    public AuditRecord.AiDetail toRecord() {
        return new AuditRecord.AiDetail(agentId, executionId, parentExecutionId, modelProvider, modelName, modelVersion,
                toolName, promptTemplateId, AuditRecordHasher.hex(promptHash), AuditRecordHasher.hex(responseHash),
                inputTokens, outputTokens, estimatedCost, currency, approvalRequired, approvalId, approvalStatus);
    }

    public Long getAuditId() { return auditId; }

    public interface Repository extends JpaRepository<AuditAiDetail, Long> {
    }
}
