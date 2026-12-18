package com.rollingstone.scm.purchaseorder.order;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * The supplier's answer for one line: accepted and rejected quantity, and a price or delivery date it proposes.
 */
@Entity
@Table(name = "po_acknowledgment_line")
public class PoAcknowledgmentLine extends GovernedEntity {

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "ack_id", nullable = false, updatable = false)
    private Long ackId;

    @Column(name = "po_line_id", nullable = false, updatable = false)
    private Long poLineId;

    @Column(name = "accepted_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal acceptedQty;

    @Column(name = "rejected_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal rejectedQty;

    @Column(name = "proposed_unit_price", updatable = false, precision = 20, scale = 6)
    private BigDecimal proposedUnitPrice;

    @Column(name = "proposed_delivery_date", updatable = false)
    private LocalDate proposedDeliveryDate;

    @Column(name = "reason_code", updatable = false, length = 64)
    private String reasonCode;

    protected PoAcknowledgmentLine() {
    }

    public PoAcknowledgmentLine(String tenantId, Long poId, Long ackId, Long poLineId, BigDecimal acceptedQty, BigDecimal rejectedQty, BigDecimal proposedUnitPrice, LocalDate proposedDeliveryDate, String reasonCode) {
        super(tenantId);
        this.poId = poId;
        this.ackId = ackId;
        this.poLineId = poLineId;
        this.acceptedQty = acceptedQty;
        this.rejectedQty = rejectedQty;
        this.proposedUnitPrice = proposedUnitPrice;
        this.proposedDeliveryDate = proposedDeliveryDate;
        this.reasonCode = reasonCode;
    }

    public Long getPoId() { return poId; }
    public Long getAckId() { return ackId; }
    public Long getPoLineId() { return poLineId; }
    public BigDecimal getAcceptedQty() { return acceptedQty; }
    public BigDecimal getRejectedQty() { return rejectedQty; }
    public BigDecimal getProposedUnitPrice() { return proposedUnitPrice; }
    public LocalDate getProposedDeliveryDate() { return proposedDeliveryDate; }
    public String getReasonCode() { return reasonCode; }

    public interface Repository extends GovernedRepository<PoAcknowledgmentLine> {
        List<PoAcknowledgmentLine> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);
    }
}
