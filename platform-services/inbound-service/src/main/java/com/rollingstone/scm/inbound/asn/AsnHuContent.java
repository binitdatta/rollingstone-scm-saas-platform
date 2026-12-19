package com.rollingstone.scm.inbound.asn;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * How much of an ASN line is packed in a handling unit.
 */
@Entity
@Table(name = "asn_hu_content", catalog = "scm_asn_db")
public class AsnHuContent extends GovernedEntity {

    @Column(name = "asn_id", nullable = false, updatable = false)
    private Long asnId;

    @Column(name = "hu_id", nullable = false, updatable = false)
    private Long huId;

    @Column(name = "asn_line_id", nullable = false, updatable = false)
    private Long asnLineId;

    @Column(name = "quantity", nullable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    protected AsnHuContent() {
    }

    public AsnHuContent(String tenantId, Long asnId, Long huId, Long asnLineId, BigDecimal quantity) {
        super(tenantId);
        this.asnId = asnId;
        this.huId = huId;
        this.asnLineId = asnLineId;
        this.quantity = quantity;
    }

    public Long getAsnId() { return asnId; }
    public Long getHuId() { return huId; }
    public Long getAsnLineId() { return asnLineId; }
    public BigDecimal getQuantity() { return quantity; }
    public void setQuantity(BigDecimal quantity) { this.quantity = quantity; }

    public interface Repository extends GovernedRepository<AsnHuContent> {
        List<AsnHuContent> findByTenantIdAndAsnId(String tenantId, Long asnId);
    }
}
