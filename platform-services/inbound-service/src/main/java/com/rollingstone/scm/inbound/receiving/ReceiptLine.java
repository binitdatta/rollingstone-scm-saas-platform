package com.rollingstone.scm.inbound.receiving;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * What was counted for one inbound order line: actual = accepted + rejected. Accepted goes onto stock at the
 * receiving location; rejected (damaged, refused) is reported to the purchase order as damaged.
 */
@Entity
@Table(name = "receipt_line")
public class ReceiptLine extends GovernedEntity {

    public enum Status { OPEN, CONFIRMED }

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "receipt_id", nullable = false, updatable = false)
    private Long receiptId;

    @Column(name = "order_line_id", nullable = false, updatable = false)
    private Long orderLineId;

    @Column(name = "line_number", nullable = false, updatable = false)
    private Integer lineNumber;

    @Column(name = "actual_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal actualQty;

    @Column(name = "accepted_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal acceptedQty;

    @Column(name = "rejected_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal rejectedQty;

    @Column(name = "lot_code", length = 64)
    private String lotCode;

    @Column(name = "expires_on")
    private LocalDate expiresOn;

    @Column(name = "receiving_location_ref", nullable = false, length = 64)
    private String receivingLocationRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected ReceiptLine() {
    }

    public ReceiptLine(String tenantId, Long orderId, Long receiptId, Long orderLineId, Integer lineNumber) {
        super(tenantId);
        this.orderId = orderId;
        this.receiptId = receiptId;
        this.orderLineId = orderLineId;
        this.lineNumber = lineNumber;
    }

    public Long getOrderId() { return orderId; }
    public Long getReceiptId() { return receiptId; }
    public Long getOrderLineId() { return orderLineId; }
    public Integer getLineNumber() { return lineNumber; }
    public BigDecimal getActualQty() { return actualQty; }
    public void setActualQty(BigDecimal actualQty) { this.actualQty = actualQty; }
    public BigDecimal getAcceptedQty() { return acceptedQty; }
    public void setAcceptedQty(BigDecimal acceptedQty) { this.acceptedQty = acceptedQty; }
    public BigDecimal getRejectedQty() { return rejectedQty; }
    public void setRejectedQty(BigDecimal rejectedQty) { this.rejectedQty = rejectedQty; }
    public String getLotCode() { return lotCode; }
    public void setLotCode(String lotCode) { this.lotCode = lotCode; }
    public LocalDate getExpiresOn() { return expiresOn; }
    public void setExpiresOn(LocalDate expiresOn) { this.expiresOn = expiresOn; }
    public String getReceivingLocationRef() { return receivingLocationRef; }
    public void setReceivingLocationRef(String receivingLocationRef) { this.receivingLocationRef = receivingLocationRef; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<ReceiptLine> {
        List<ReceiptLine> findByTenantIdAndReceiptIdOrderByLineNumber(String tenantId, Long receiptId);

        List<ReceiptLine> findByTenantIdAndIdIn(String tenantId, Collection<Long> ids);

        List<ReceiptLine> findByTenantIdAndOrderIdAndStatus(String tenantId, Long orderId, Status status);

        List<ReceiptLine> findByTenantIdAndOrderLineIdOrderById(String tenantId, Long orderLineId);
    }
}
