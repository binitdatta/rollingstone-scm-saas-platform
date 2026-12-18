package com.rollingstone.scm.purchaseorder.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * A receipt, reversal or return reported by receiving against a delivery schedule, in the line's purchase unit.
 * ({@code sourceEventId}, {@code receiptLineRef}) is unique: the same report twice is recognised and not counted again.
 * Append-only (V3 triggers).
 */
@Entity
@Table(name = "po_receipt_event")
public class PoReceiptEvent extends GovernedEntity {

    public enum Movement { RECEIPT, REVERSAL, RETURN }

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "po_line_id", nullable = false, updatable = false)
    private Long poLineId;

    @Column(name = "schedule_id", nullable = false, updatable = false)
    private Long scheduleId;

    @Column(name = "source_event_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] sourceEventId;

    @Column(name = "receipt_line_ref", nullable = false, updatable = false, length = 64)
    private String receiptLineRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "movement_type", nullable = false, updatable = false, length = 64)
    private Movement movementType;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "uom_code", nullable = false, updatable = false, length = 64)
    private String uomCode;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected PoReceiptEvent() {
    }

    public PoReceiptEvent(String tenantId, Long poId, Long poLineId, Long scheduleId, byte[] sourceEventId, String receiptLineRef, Movement movementType, BigDecimal quantity, String uomCode, Instant occurredAt) {
        super(tenantId);
        this.poId = poId;
        this.poLineId = poLineId;
        this.scheduleId = scheduleId;
        this.sourceEventId = sourceEventId;
        this.receiptLineRef = receiptLineRef;
        this.movementType = movementType;
        this.quantity = quantity;
        this.uomCode = uomCode;
        this.occurredAt = occurredAt;
    }

    public Long getPoId() { return poId; }
    public Long getPoLineId() { return poLineId; }
    public Long getScheduleId() { return scheduleId; }
    public byte[] getSourceEventId() { return sourceEventId; }
    public String getReceiptLineRef() { return receiptLineRef; }
    public Movement getMovementType() { return movementType; }
    public BigDecimal getQuantity() { return quantity; }
    public String getUomCode() { return uomCode; }
    public Instant getOccurredAt() { return occurredAt; }

    public interface Repository extends GovernedRepository<PoReceiptEvent> {
        List<PoReceiptEvent> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);

        Optional<PoReceiptEvent> findByTenantIdAndSourceEventIdAndReceiptLineRef(String tenantId, byte[] sourceEventId, String receiptLineRef);

        List<PoReceiptEvent> findByTenantIdAndPoLineIdOrderByIdDesc(String tenantId, Long poLineId);
    }
}
