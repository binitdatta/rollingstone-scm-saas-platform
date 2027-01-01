package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * The refund of one return line: goods after discount, tax and freight, less the restocking fee.
 */
@Entity
@Table(name = "refund_line", catalog = "scm_returns_db")
public class RefundLine extends GovernedEntity {

    @Column(name = "refund_id", nullable = false, updatable = false)
    private Long refundId;

    @Column(name = "line_id", nullable = false, updatable = false)
    private Long lineId;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "amount", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal amount;

    @Column(name = "tax_amount", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal taxAmount;

    @Column(name = "freight_amount", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal freightAmount;

    @Column(name = "fee_amount", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal feeAmount;

    protected RefundLine() {
    }

    public RefundLine(String tenantId, Long refundId, Long lineId, BigDecimal quantity, BigDecimal amount, BigDecimal taxAmount, BigDecimal freightAmount, BigDecimal feeAmount) {
        super(tenantId);
        this.refundId = refundId;
        this.lineId = lineId;
        this.quantity = quantity;
        this.amount = amount;
        this.taxAmount = taxAmount;
        this.freightAmount = freightAmount;
        this.feeAmount = feeAmount;
    }

    public Long getRefundId() { return refundId; }
    public Long getLineId() { return lineId; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getAmount() { return amount; }
    public BigDecimal getTaxAmount() { return taxAmount; }
    public BigDecimal getFreightAmount() { return freightAmount; }
    public BigDecimal getFeeAmount() { return feeAmount; }

    public interface Repository extends GovernedRepository<RefundLine> {
        List<RefundLine> findByTenantIdAndRefundIdOrderById(String tenantId, Long refundId);
    }
}
