package com.rollingstone.scm.purchaseorder.order;

import java.math.BigDecimal;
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
 * One item on an order: quantity in the purchase unit ({@code uomCode}, holding {@code baseUnitsPerUom} base units),
 * price, discount and tax. {@code receivedQty} and {@code cancelledQty} move only through receipts and approved
 * cancellations; the tolerances come from the order type when the line is created.
 */
@Entity
@Table(name = "purchase_order_line")
public class PurchaseOrderLine extends GovernedEntity {

    public enum Status { OPEN, PARTIAL, RECEIVED, CANCELLED, CLOSED }

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "line_number", nullable = false, updatable = false)
    private Integer lineNumber;

    @Column(name = "item_ref", nullable = false, length = 64)
    private String itemRef;

    @Column(name = "supplier_item_ref", length = 128)
    private String supplierItemRef;

    @Column(name = "item_description", nullable = false, length = 200)
    private String itemDescription;

    @Column(name = "ordered_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal orderedQty;

    @Column(name = "cancelled_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal cancelledQty;

    @Column(name = "received_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal receivedQty;

    @Column(name = "uom_code", nullable = false, length = 64)
    private String uomCode;

    @Column(name = "unit_price", nullable = false, precision = 20, scale = 6)
    private BigDecimal unitPrice;

    @Column(name = "base_units_per_uom", nullable = false, precision = 20, scale = 6)
    private BigDecimal baseUnitsPerUom;

    @Column(name = "contract_unit_price", precision = 20, scale = 6)
    private BigDecimal contractUnitPrice;

    @Column(name = "discount_amount", nullable = false, precision = 20, scale = 6)
    private BigDecimal discountAmount;

    @Column(name = "tax_amount", nullable = false, precision = 20, scale = 6)
    private BigDecimal taxAmount;

    @Column(name = "line_total", nullable = false, precision = 20, scale = 6)
    private BigDecimal lineTotal;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "over_receipt_pct", nullable = false, precision = 7, scale = 4)
    private BigDecimal overReceiptPct;

    @Column(name = "under_receipt_pct", nullable = false, precision = 7, scale = 4)
    private BigDecimal underReceiptPct;

    protected PurchaseOrderLine() {
    }

    public PurchaseOrderLine(String tenantId, Long poId, Integer lineNumber) {
        super(tenantId);
        this.poId = poId;
        this.lineNumber = lineNumber;
    }

    public Long getPoId() { return poId; }
    public Integer getLineNumber() { return lineNumber; }
    public String getItemRef() { return itemRef; }
    public void setItemRef(String itemRef) { this.itemRef = itemRef; }
    public String getSupplierItemRef() { return supplierItemRef; }
    public void setSupplierItemRef(String supplierItemRef) { this.supplierItemRef = supplierItemRef; }
    public String getItemDescription() { return itemDescription; }
    public void setItemDescription(String itemDescription) { this.itemDescription = itemDescription; }
    public BigDecimal getOrderedQty() { return orderedQty; }
    public void setOrderedQty(BigDecimal orderedQty) { this.orderedQty = orderedQty; }
    public BigDecimal getCancelledQty() { return cancelledQty; }
    public void setCancelledQty(BigDecimal cancelledQty) { this.cancelledQty = cancelledQty; }
    public BigDecimal getReceivedQty() { return receivedQty; }
    public void setReceivedQty(BigDecimal receivedQty) { this.receivedQty = receivedQty; }
    public String getUomCode() { return uomCode; }
    public void setUomCode(String uomCode) { this.uomCode = uomCode; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal unitPrice) { this.unitPrice = unitPrice; }
    public BigDecimal getBaseUnitsPerUom() { return baseUnitsPerUom; }
    public void setBaseUnitsPerUom(BigDecimal baseUnitsPerUom) { this.baseUnitsPerUom = baseUnitsPerUom; }
    public BigDecimal getContractUnitPrice() { return contractUnitPrice; }
    public void setContractUnitPrice(BigDecimal contractUnitPrice) { this.contractUnitPrice = contractUnitPrice; }
    public BigDecimal getDiscountAmount() { return discountAmount; }
    public void setDiscountAmount(BigDecimal discountAmount) { this.discountAmount = discountAmount; }
    public BigDecimal getTaxAmount() { return taxAmount; }
    public void setTaxAmount(BigDecimal taxAmount) { this.taxAmount = taxAmount; }
    public BigDecimal getLineTotal() { return lineTotal; }
    public void setLineTotal(BigDecimal lineTotal) { this.lineTotal = lineTotal; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public BigDecimal getOverReceiptPct() { return overReceiptPct; }
    public void setOverReceiptPct(BigDecimal overReceiptPct) { this.overReceiptPct = overReceiptPct; }
    public BigDecimal getUnderReceiptPct() { return underReceiptPct; }
    public void setUnderReceiptPct(BigDecimal underReceiptPct) { this.underReceiptPct = underReceiptPct; }

    /** Ordered minus cancelled: what the supplier still owes in total. */
    public BigDecimal netOrdered() { return orderedQty.subtract(cancelledQty); }

    /** What is still to come: net ordered minus received (never below zero). */
    public BigDecimal openQty() { return netOrdered().subtract(receivedQty).max(BigDecimal.ZERO); }

    public interface Repository extends GovernedRepository<PurchaseOrderLine> {
        List<PurchaseOrderLine> findByTenantIdAndPoIdOrderByLineNumber(String tenantId, Long poId);

        Optional<PurchaseOrderLine> findByTenantIdAndPoIdAndLineNumber(String tenantId, Long poId, Integer lineNumber);
    }
}
