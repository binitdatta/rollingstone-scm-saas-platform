package com.rollingstone.scm.inbound.asn;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * One shipped item of an ASN. po_line_ref / po_schedule_ref hold the purchase order line and schedule NUMBERS.
 */
@Entity
@Table(name = "asn_line", catalog = "scm_asn_db")
public class AsnLine extends GovernedEntity {

    @Column(name = "asn_id", nullable = false, updatable = false)
    private Long asnId;

    @Column(name = "asn_order_id")
    private Long asnOrderId;

    @Column(name = "line_number", nullable = false, updatable = false)
    private Integer lineNumber;

    @Column(name = "po_line_ref")
    private Long poLineRef;

    @Column(name = "po_schedule_ref")
    private Long poScheduleRef;

    @Column(name = "item_ref", nullable = false, length = 64)
    private String itemRef;

    @Column(name = "shipped_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal shippedQty;

    @Column(name = "uom_code", nullable = false, length = 64)
    private String uomCode;

    @Column(name = "lot_code", length = 64)
    private String lotCode;

    @Column(name = "expiry_date")
    private LocalDate expiryDate;

    @Column(name = "origin_country", columnDefinition = "char(2)")
    private String originCountry;

    protected AsnLine() {
    }

    public AsnLine(String tenantId, Long asnId, Integer lineNumber) {
        super(tenantId);
        this.asnId = asnId;
        this.lineNumber = lineNumber;
    }

    public Long getAsnId() { return asnId; }
    public Long getAsnOrderId() { return asnOrderId; }
    public void setAsnOrderId(Long asnOrderId) { this.asnOrderId = asnOrderId; }
    public Integer getLineNumber() { return lineNumber; }
    public Long getPoLineRef() { return poLineRef; }
    public void setPoLineRef(Long poLineRef) { this.poLineRef = poLineRef; }
    public Long getPoScheduleRef() { return poScheduleRef; }
    public void setPoScheduleRef(Long poScheduleRef) { this.poScheduleRef = poScheduleRef; }
    public String getItemRef() { return itemRef; }
    public void setItemRef(String itemRef) { this.itemRef = itemRef; }
    public BigDecimal getShippedQty() { return shippedQty; }
    public void setShippedQty(BigDecimal shippedQty) { this.shippedQty = shippedQty; }
    public String getUomCode() { return uomCode; }
    public void setUomCode(String uomCode) { this.uomCode = uomCode; }
    public String getLotCode() { return lotCode; }
    public void setLotCode(String lotCode) { this.lotCode = lotCode; }
    public LocalDate getExpiryDate() { return expiryDate; }
    public void setExpiryDate(LocalDate expiryDate) { this.expiryDate = expiryDate; }
    public String getOriginCountry() { return originCountry; }
    public void setOriginCountry(String originCountry) { this.originCountry = originCountry; }

    public interface Repository extends GovernedRepository<AsnLine> {
        List<AsnLine> findByTenantIdAndAsnIdOrderByLineNumber(String tenantId, Long asnId);
    }
}
