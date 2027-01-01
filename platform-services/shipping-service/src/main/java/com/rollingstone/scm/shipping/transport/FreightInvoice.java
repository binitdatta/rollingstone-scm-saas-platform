package com.rollingstone.scm.shipping.transport;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * The carrier's invoice for a load, compared with the agreed price. APPROVED by the comparison itself or by a person; DISPUTED: the carrier
 * must send a corrected one.
 */
@Entity
@Table(name = "freight_invoice", catalog = "scm_transportation_execution_db")
public class FreightInvoice extends GovernedEntity {

    public enum Status { TO_DECIDE, APPROVED, DISPUTED }

    @Column(name = "load_id", nullable = false, updatable = false)
    private Long loadId;

    @Column(name = "carrier_ref", nullable = false, updatable = false, length = 64)
    private String carrierRef;

    @Column(name = "invoice_number", nullable = false, updatable = false, length = 64)
    private String invoiceNumber;

    @Column(name = "amount", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, updatable = false, columnDefinition = "char(3)")
    private String currency;

    @Column(name = "agreed_amount", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal agreedAmount;

    @Column(name = "reason", nullable = false, updatable = false, length = 1000)
    private String reason;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "decided_by", length = 255)
    private String decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "comment", length = 1000)
    private String comment;

    protected FreightInvoice() {
    }

    public FreightInvoice(String tenantId, Long loadId, String carrierRef, String invoiceNumber, BigDecimal amount, String currency, BigDecimal agreedAmount, String reason) {
        super(tenantId);
        this.loadId = loadId;
        this.carrierRef = carrierRef;
        this.invoiceNumber = invoiceNumber;
        this.amount = amount;
        this.currency = currency;
        this.agreedAmount = agreedAmount;
        this.reason = reason;
    }

    public Long getLoadId() { return loadId; }
    public String getCarrierRef() { return carrierRef; }
    public String getInvoiceNumber() { return invoiceNumber; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public BigDecimal getAgreedAmount() { return agreedAmount; }
    public String getReason() { return reason; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getDecidedBy() { return decidedBy; }
    public void setDecidedBy(String decidedBy) { this.decidedBy = decidedBy; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }
    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }

    public interface Repository extends GovernedRepository<FreightInvoice> {
        List<FreightInvoice> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);

        boolean existsByTenantIdAndCarrierRefAndInvoiceNumber(String tenantId, String carrierRef, String invoiceNumber);

        long countByTenantIdAndStatus(String tenantId, Status status);
    }
}
