package com.rollingstone.scm.inbound.receiving;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * One expected item of an inbound order: which purchase order line and delivery it receives against, for which
 * inventory owner, and the over-receipt tolerance the purchase order allows.
 */
@Entity
@Table(name = "inbound_order_line")
public class InboundOrderLine extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "line_number", nullable = false, updatable = false)
    private Integer lineNumber;

    @Column(name = "item_ref", nullable = false, length = 64)
    private String itemRef;

    @Column(name = "owner_ref", nullable = false, length = 64)
    private String ownerRef;

    @Column(name = "po_line_ref")
    private Long poLineRef;

    @Column(name = "po_schedule_ref")
    private Long poScheduleRef;

    @Column(name = "po_number", length = 64)
    private String poNumber;

    @Column(name = "asn_line_ref")
    private Long asnLineRef;

    @Column(name = "over_receipt_pct", nullable = false, precision = 7, scale = 4)
    private BigDecimal overReceiptPct;

    @Column(name = "expected_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal expectedQty;

    @Column(name = "received_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal receivedQty;

    @Column(name = "uom_code", nullable = false, length = 64)
    private String uomCode;

    @Column(name = "base_units_per_uom", nullable = false, precision = 20, scale = 6)
    private BigDecimal baseUnitsPerUom;

    protected InboundOrderLine() {
    }

    public InboundOrderLine(String tenantId, Long orderId, Integer lineNumber) {
        super(tenantId);
        this.orderId = orderId;
        this.lineNumber = lineNumber;
    }

    public Long getOrderId() { return orderId; }
    public Integer getLineNumber() { return lineNumber; }
    public String getItemRef() { return itemRef; }
    public void setItemRef(String itemRef) { this.itemRef = itemRef; }
    public String getOwnerRef() { return ownerRef; }
    public void setOwnerRef(String ownerRef) { this.ownerRef = ownerRef; }
    public Long getPoLineRef() { return poLineRef; }
    public void setPoLineRef(Long poLineRef) { this.poLineRef = poLineRef; }
    public Long getPoScheduleRef() { return poScheduleRef; }
    public void setPoScheduleRef(Long poScheduleRef) { this.poScheduleRef = poScheduleRef; }
    public String getPoNumber() { return poNumber; }
    public void setPoNumber(String poNumber) { this.poNumber = poNumber; }
    public Long getAsnLineRef() { return asnLineRef; }
    public void setAsnLineRef(Long asnLineRef) { this.asnLineRef = asnLineRef; }
    public BigDecimal getOverReceiptPct() { return overReceiptPct; }
    public void setOverReceiptPct(BigDecimal overReceiptPct) { this.overReceiptPct = overReceiptPct; }
    public BigDecimal getExpectedQty() { return expectedQty; }
    public void setExpectedQty(BigDecimal expectedQty) { this.expectedQty = expectedQty; }
    public BigDecimal getReceivedQty() { return receivedQty; }
    public void setReceivedQty(BigDecimal receivedQty) { this.receivedQty = receivedQty; }
    public String getUomCode() { return uomCode; }
    public void setUomCode(String uomCode) { this.uomCode = uomCode; }
    public BigDecimal getBaseUnitsPerUom() { return baseUnitsPerUom; }
    public void setBaseUnitsPerUom(BigDecimal baseUnitsPerUom) { this.baseUnitsPerUom = baseUnitsPerUom; }

    public interface Repository extends GovernedRepository<InboundOrderLine> {
        List<InboundOrderLine> findByTenantIdAndOrderIdOrderByLineNumber(String tenantId, Long orderId);
    }
}
