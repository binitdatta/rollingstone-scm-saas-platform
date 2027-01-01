package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * Somebody looked at returned goods and gave them a grade (A as new ... D unusable). Append-only.
 */
@Entity
@Table(name = "return_inspection", catalog = "scm_returns_db")
public class ReturnInspection extends GovernedEntity {

    @Column(name = "receipt_line_id", nullable = false, updatable = false)
    private Long receiptLineId;

    @Column(name = "inspection_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] inspectionUuid;

    @Column(name = "inspected_at", nullable = false, updatable = false)
    private Instant inspectedAt;

    @Column(name = "inspector", nullable = false, updatable = false, length = 255)
    private String inspector;

    @Column(name = "grade", nullable = false, updatable = false, length = 64)
    private String grade;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    @Column(name = "status", nullable = false, updatable = false, length = 64)
    private String status;

    protected ReturnInspection() {
    }

    public ReturnInspection(String tenantId, Long receiptLineId, byte[] inspectionUuid, Instant inspectedAt, String inspector, String grade, BigDecimal quantity, String comment, String status) {
        super(tenantId);
        this.receiptLineId = receiptLineId;
        this.inspectionUuid = inspectionUuid;
        this.inspectedAt = inspectedAt;
        this.inspector = inspector;
        this.grade = grade;
        this.quantity = quantity;
        this.comment = comment;
        this.status = status;
    }

    public Long getReceiptLineId() { return receiptLineId; }
    public byte[] getInspectionUuid() { return inspectionUuid; }
    public Instant getInspectedAt() { return inspectedAt; }
    public String getInspector() { return inspector; }
    public String getGrade() { return grade; }
    public BigDecimal getQuantity() { return quantity; }
    public String getComment() { return comment; }
    public String getStatus() { return status; }

    public interface Repository extends GovernedRepository<ReturnInspection> {
        List<ReturnInspection> findByTenantIdAndReceiptLineIdInOrderById(String tenantId, Collection<Long> receiptLineIds);
    }
}
