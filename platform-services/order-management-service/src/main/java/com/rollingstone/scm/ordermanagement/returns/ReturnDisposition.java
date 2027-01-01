package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * What happens to graded goods; DONE once inventory has booked it, REPLACED when inventory refused it and
 * somebody decided again.
 */
@Entity
@Table(name = "return_disposition", catalog = "scm_returns_db")
public class ReturnDisposition extends GovernedEntity {

    public enum Type { RESTOCK, REPAIR, RETURN_TO_VENDOR, SCRAP }

    public enum Status { SENDING, DONE, FAILED, REPLACED }

    @Column(name = "receipt_line_id", nullable = false, updatable = false)
    private Long receiptLineId;

    @Column(name = "inspection_id", nullable = false, updatable = false)
    private Long inspectionId;

    @Column(name = "disposition_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] dispositionUuid;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "disposition_type", nullable = false, updatable = false, length = 64)
    private Type dispositionType;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "disposal_method", updatable = false, length = 64)
    private String disposalMethod;

    @Column(name = "evidence_ref", updatable = false, length = 255)
    private String evidenceRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected ReturnDisposition() {
    }

    public ReturnDisposition(String tenantId, Long receiptLineId, Long inspectionId, byte[] dispositionUuid, Type dispositionType, BigDecimal quantity, String disposalMethod, String evidenceRef) {
        super(tenantId);
        this.receiptLineId = receiptLineId;
        this.inspectionId = inspectionId;
        this.dispositionUuid = dispositionUuid;
        this.dispositionType = dispositionType;
        this.quantity = quantity;
        this.disposalMethod = disposalMethod;
        this.evidenceRef = evidenceRef;
    }

    public Long getReceiptLineId() { return receiptLineId; }
    public Long getInspectionId() { return inspectionId; }
    public byte[] getDispositionUuid() { return dispositionUuid; }
    public Type getDispositionType() { return dispositionType; }
    public BigDecimal getQuantity() { return quantity; }
    public String getDisposalMethod() { return disposalMethod; }
    public String getEvidenceRef() { return evidenceRef; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<ReturnDisposition> {
        List<ReturnDisposition> findByTenantIdAndReceiptLineIdInOrderById(String tenantId, Collection<Long> receiptLineIds);

        Optional<ReturnDisposition> findByTenantIdAndId(String tenantId, Long id);
    }
}
