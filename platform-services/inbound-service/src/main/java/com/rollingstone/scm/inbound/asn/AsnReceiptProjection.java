package com.rollingstone.scm.inbound.asn;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * What receiving reported against an ASN line (append-only). receipt_event_id is the receipt line's command id, so a
 * receipt is counted once; receipt_ref is the inbound receipt id.
 */
@Entity
@Table(name = "asn_receipt_projection", catalog = "scm_asn_db")
public class AsnReceiptProjection extends GovernedEntity {

    @Column(name = "asn_id", nullable = false, updatable = false)
    private Long asnId;

    @Column(name = "asn_line_id", nullable = false, updatable = false)
    private Long asnLineId;

    @Column(name = "receipt_event_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] receiptEventId;

    @Column(name = "receipt_ref", nullable = false, updatable = false)
    private Long receiptRef;

    @Column(name = "quantity_delta", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantityDelta;

    @Column(name = "event_time", nullable = false, updatable = false)
    private Instant eventTime;

    protected AsnReceiptProjection() {
    }

    public AsnReceiptProjection(String tenantId, Long asnId, Long asnLineId, byte[] receiptEventId, Long receiptRef, BigDecimal quantityDelta, Instant eventTime) {
        super(tenantId);
        this.asnId = asnId;
        this.asnLineId = asnLineId;
        this.receiptEventId = receiptEventId;
        this.receiptRef = receiptRef;
        this.quantityDelta = quantityDelta;
        this.eventTime = eventTime;
    }

    public Long getAsnId() { return asnId; }
    public Long getAsnLineId() { return asnLineId; }
    public byte[] getReceiptEventId() { return receiptEventId; }
    public Long getReceiptRef() { return receiptRef; }
    public BigDecimal getQuantityDelta() { return quantityDelta; }
    public Instant getEventTime() { return eventTime; }

    public interface Repository extends GovernedRepository<AsnReceiptProjection> {
        List<AsnReceiptProjection> findByTenantIdAndAsnId(String tenantId, Long asnId);
    }
}
