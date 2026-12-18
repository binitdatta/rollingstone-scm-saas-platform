package com.rollingstone.scm.purchaseorder.order;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * A tax on a line: rate times the taxable amount (quantity x price - discount), per tax code and jurisdiction.
 */
@Entity
@Table(name = "po_tax_detail")
public class PoTaxDetail extends GovernedEntity {

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "po_line_id", nullable = false, updatable = false)
    private Long poLineId;

    @Column(name = "tax_code", nullable = false, length = 64)
    private String taxCode;

    @Column(name = "jurisdiction_code", nullable = false, length = 64)
    private String jurisdictionCode;

    @Column(name = "taxable_amount", nullable = false, precision = 20, scale = 6)
    private BigDecimal taxableAmount;

    @Column(name = "tax_rate", nullable = false, precision = 9, scale = 6)
    private BigDecimal taxRate;

    @Column(name = "tax_amount", nullable = false, precision = 20, scale = 6)
    private BigDecimal taxAmount;

    protected PoTaxDetail() {
    }

    public PoTaxDetail(String tenantId, Long poId, Long poLineId) {
        super(tenantId);
        this.poId = poId;
        this.poLineId = poLineId;
    }

    public Long getPoId() { return poId; }
    public Long getPoLineId() { return poLineId; }
    public String getTaxCode() { return taxCode; }
    public void setTaxCode(String taxCode) { this.taxCode = taxCode; }
    public String getJurisdictionCode() { return jurisdictionCode; }
    public void setJurisdictionCode(String jurisdictionCode) { this.jurisdictionCode = jurisdictionCode; }
    public BigDecimal getTaxableAmount() { return taxableAmount; }
    public void setTaxableAmount(BigDecimal taxableAmount) { this.taxableAmount = taxableAmount; }
    public BigDecimal getTaxRate() { return taxRate; }
    public void setTaxRate(BigDecimal taxRate) { this.taxRate = taxRate; }
    public BigDecimal getTaxAmount() { return taxAmount; }
    public void setTaxAmount(BigDecimal taxAmount) { this.taxAmount = taxAmount; }

    public interface Repository extends GovernedRepository<PoTaxDetail> {
        List<PoTaxDetail> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);
    }
}
