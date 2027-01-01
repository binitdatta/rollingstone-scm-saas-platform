package com.rollingstone.scm.ordermanagement.returns;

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
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * The money for one receipt: worked out when everything on it is graded, then decided by a person who did not request the return.
 */
@Entity
@Table(name = "refund_request", catalog = "scm_returns_db")
public class RefundRequest extends GovernedEntity {

    public enum Status { PROPOSED, PAID, REJECTED }

    @Column(name = "authorization_id", nullable = false, updatable = false)
    private Long authorizationId;

    @Column(name = "refund_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] refundUuid;

    @Column(name = "refund_number", nullable = false, updatable = false, length = 64)
    private String refundNumber;

    @Column(name = "receipt_id", nullable = false, updatable = false)
    private Long receiptId;

    @Column(name = "currency", nullable = false, updatable = false, columnDefinition = "char(3)")
    private String currency;

    @Column(name = "calculated_amount", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal calculatedAmount;

    @Column(name = "amount", nullable = false, precision = 20, scale = 6)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "payment_ref", length = 255)
    private String paymentRef;

    @Column(name = "decided_by", length = 255)
    private String decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "comment", length = 1000)
    private String comment;

    protected RefundRequest() {
    }

    public RefundRequest(String tenantId, Long authorizationId, byte[] refundUuid, String refundNumber, Long receiptId, String currency, BigDecimal calculatedAmount) {
        super(tenantId);
        this.authorizationId = authorizationId;
        this.refundUuid = refundUuid;
        this.refundNumber = refundNumber;
        this.receiptId = receiptId;
        this.currency = currency;
        this.calculatedAmount = calculatedAmount;
    }

    public Long getAuthorizationId() { return authorizationId; }
    public byte[] getRefundUuid() { return refundUuid; }
    public String getRefundNumber() { return refundNumber; }
    public Long getReceiptId() { return receiptId; }
    public String getCurrency() { return currency; }
    public BigDecimal getCalculatedAmount() { return calculatedAmount; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getPaymentRef() { return paymentRef; }
    public void setPaymentRef(String paymentRef) { this.paymentRef = paymentRef; }
    public String getDecidedBy() { return decidedBy; }
    public void setDecidedBy(String decidedBy) { this.decidedBy = decidedBy; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }
    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }

    public interface Repository extends GovernedRepository<RefundRequest> {
        List<RefundRequest> findByTenantIdAndAuthorizationIdOrderById(String tenantId, Long authorizationId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @Query("select e.id, e.authorizationId from RefundRequest e where e.tenantId = :tenantId and e.refundNumber = :number")
        List<Object[]> keys(@Param("tenantId") String tenantId, @Param("number") String number);

        /** Base units of an order line that a refund (proposed or paid) already covers, over all its returns. */
        @Query("select coalesce(sum(l.quantity), 0) from RefundLine l, RefundRequest r, ReturnLine x where l.tenantId = :tenantId and r.id = l.refundId and x.id = l.lineId"
                + " and x.orderLineId = :orderLineId and r.status <> com.rollingstone.scm.ordermanagement.returns.RefundRequest.Status.REJECTED")
        BigDecimal refundedQty(@Param("tenantId") String tenantId, @Param("orderLineId") Long orderLineId);
    }
}
