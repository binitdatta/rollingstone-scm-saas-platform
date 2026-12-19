package com.rollingstone.scm.inbound.asn;

import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * A purchase order an ASN ships against (its id, number and the revision the supplier shipped to).
 */
@Entity
@Table(name = "asn_order", catalog = "scm_asn_db")
public class AsnOrder extends GovernedEntity {

    @Column(name = "asn_id", nullable = false, updatable = false)
    private Long asnId;

    @Column(name = "po_ref", nullable = false, updatable = false)
    private Long poRef;

    @Column(name = "po_number", nullable = false, length = 64)
    private String poNumber;

    @Column(name = "po_revision", nullable = false)
    private Integer poRevision;

    protected AsnOrder() {
    }

    public AsnOrder(String tenantId, Long asnId, Long poRef, String poNumber, Integer poRevision) {
        super(tenantId);
        this.asnId = asnId;
        this.poRef = poRef;
        this.poNumber = poNumber;
        this.poRevision = poRevision;
    }

    public Long getAsnId() { return asnId; }
    public Long getPoRef() { return poRef; }
    public String getPoNumber() { return poNumber; }
    public void setPoNumber(String poNumber) { this.poNumber = poNumber; }
    public Integer getPoRevision() { return poRevision; }
    public void setPoRevision(Integer poRevision) { this.poRevision = poRevision; }

    public interface Repository extends GovernedRepository<AsnOrder> {
        List<AsnOrder> findByTenantIdAndAsnIdOrderById(String tenantId, Long asnId);
    }
}
