package com.rollingstone.scm.inbound.receiving;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * How much of a receipt line is on a received unit.
 */
@Entity
@Table(name = "receipt_hu_content")
public class ReceiptHuContent extends GovernedEntity {

    @Column(name = "receipt_id", nullable = false, updatable = false)
    private Long receiptId;

    @Column(name = "hu_id", nullable = false, updatable = false)
    private Long huId;

    @Column(name = "receipt_line_id", nullable = false, updatable = false)
    private Long receiptLineId;

    @Column(name = "quantity", nullable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    protected ReceiptHuContent() {
    }

    public ReceiptHuContent(String tenantId, Long receiptId, Long huId, Long receiptLineId, BigDecimal quantity) {
        super(tenantId);
        this.receiptId = receiptId;
        this.huId = huId;
        this.receiptLineId = receiptLineId;
        this.quantity = quantity;
    }

    public Long getReceiptId() { return receiptId; }
    public Long getHuId() { return huId; }
    public Long getReceiptLineId() { return receiptLineId; }
    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }

    public interface Repository extends GovernedRepository<ReceiptHuContent> {
        List<ReceiptHuContent> findByTenantIdAndReceiptId(String tenantId, Long receiptId);

        List<ReceiptHuContent> findByTenantIdAndReceiptLineId(String tenantId, Long receiptLineId);
    }
}
