package com.rollingstone.scm.purchaseorder.order;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * A difference between what was ordered and what arrived (over the tolerance, short at closing, damaged, wrong
 * item), for the buyer to investigate and resolve or waive.
 */
@Entity
@Table(name = "po_receipt_discrepancy")
public class PoReceiptDiscrepancy extends GovernedEntity {

    public enum Type { OVERAGE, SHORTAGE, DAMAGE, WRONG_ITEM }

    public enum Resolution { OPEN, INVESTIGATING, RESOLVED, WAIVED }

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "po_line_id", nullable = false, updatable = false)
    private Long poLineId;

    @Column(name = "receipt_event_id", nullable = false, updatable = false)
    private Long receiptEventId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "discrepancy_type", nullable = false, updatable = false, length = 64)
    private Type discrepancyType;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "resolution_status", nullable = false, length = 64)
    private Resolution resolutionStatus;

    @Column(name = "resolution_note", length = 1000)
    private String resolutionNote;

    protected PoReceiptDiscrepancy() {
    }

    public PoReceiptDiscrepancy(String tenantId, Long poId, Long poLineId, Long receiptEventId, Type discrepancyType, BigDecimal quantity) {
        super(tenantId);
        this.poId = poId;
        this.poLineId = poLineId;
        this.receiptEventId = receiptEventId;
        this.discrepancyType = discrepancyType;
        this.quantity = quantity;
    }

    public Long getPoId() { return poId; }
    public Long getPoLineId() { return poLineId; }
    public Long getReceiptEventId() { return receiptEventId; }
    public Type getDiscrepancyType() { return discrepancyType; }
    public BigDecimal getQuantity() { return quantity; }
    public Resolution getResolutionStatus() { return resolutionStatus; }
    public void setResolutionStatus(Resolution resolutionStatus) { this.resolutionStatus = resolutionStatus; }
    public String getResolutionNote() { return resolutionNote; }
    public void setResolutionNote(String resolutionNote) { this.resolutionNote = resolutionNote; }

    public interface Repository extends GovernedRepository<PoReceiptDiscrepancy> {
        List<PoReceiptDiscrepancy> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);

        long countByTenantIdAndResolutionStatusIn(String tenantId, Collection<Resolution> statuses);

        @Query("""
                select d from PoReceiptDiscrepancy d where d.tenantId = :tenantId and (:status is null or d.resolutionStatus = :status)
                order by d.id desc""")
        Page<PoReceiptDiscrepancy> search(@Param("tenantId") String tenantId, @Param("status") Resolution status, Pageable pageable);
    }
}
