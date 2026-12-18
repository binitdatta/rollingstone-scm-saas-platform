package com.rollingstone.scm.purchaseorder.order;

import java.math.BigDecimal;
import java.util.List;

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
 * A charge on the order or on one line (freight, handling, duty ...), added to the grand total.
 */
@Entity
@Table(name = "po_charge")
public class PoCharge extends GovernedEntity {

    public enum Type { FREIGHT, HANDLING, DUTY, OTHER }

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Column(name = "po_line_id")
    private Long poLineId;

    @Column(name = "charge_code", nullable = false, length = 64)
    private String chargeCode;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "charge_type", nullable = false, length = 64)
    private Type chargeType;

    @Column(name = "amount", nullable = false, precision = 20, scale = 6)
    private BigDecimal amount;

    protected PoCharge() {
    }

    public PoCharge(String tenantId, Long poId) {
        super(tenantId);
        this.poId = poId;
    }

    public Long getPoId() { return poId; }
    public Long getPoLineId() { return poLineId; }
    public void setPoLineId(Long poLineId) { this.poLineId = poLineId; }
    public String getChargeCode() { return chargeCode; }
    public void setChargeCode(String chargeCode) { this.chargeCode = chargeCode; }
    public Type getChargeType() { return chargeType; }
    public void setChargeType(Type chargeType) { this.chargeType = chargeType; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public interface Repository extends GovernedRepository<PoCharge> {
        List<PoCharge> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);
    }
}
