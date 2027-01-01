package com.rollingstone.scm.ordermanagement.returns;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * One arrival of returned goods at a facility.
 */
@Entity
@Table(name = "return_receipt", catalog = "scm_returns_db")
public class ReturnReceipt extends GovernedEntity {

    public enum Status { RECEIVED, GRADED, WITHDRAWN }

    @Column(name = "authorization_id", nullable = false, updatable = false)
    private Long authorizationId;

    @Column(name = "receipt_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] receiptUuid;

    @Column(name = "receipt_number", nullable = false, updatable = false, length = 64)
    private String receiptNumber;

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected ReturnReceipt() {
    }

    public ReturnReceipt(String tenantId, Long authorizationId, byte[] receiptUuid, String receiptNumber, String facilityRef, Instant receivedAt) {
        super(tenantId);
        this.authorizationId = authorizationId;
        this.receiptUuid = receiptUuid;
        this.receiptNumber = receiptNumber;
        this.facilityRef = facilityRef;
        this.receivedAt = receivedAt;
    }

    public Long getAuthorizationId() { return authorizationId; }
    public byte[] getReceiptUuid() { return receiptUuid; }
    public String getReceiptNumber() { return receiptNumber; }
    public String getFacilityRef() { return facilityRef; }
    public Instant getReceivedAt() { return receivedAt; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<ReturnReceipt> {
        List<ReturnReceipt> findByTenantIdAndAuthorizationIdOrderById(String tenantId, Long authorizationId);
    }
}
