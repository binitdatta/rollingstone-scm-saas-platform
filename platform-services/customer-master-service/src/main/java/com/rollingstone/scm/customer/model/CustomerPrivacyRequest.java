package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;

/** A data subject request (access, correction, erasure, restriction) with its legal due date. */
@Entity
@Table(name = "customer_privacy_request")
public class CustomerPrivacyRequest extends GovernedEntity {

    public enum RequestType { ACCESS, CORRECTION, ERASURE, RESTRICTION }

    public enum RequestStatus { OPEN, REVIEW, COMPLETED, REJECTED }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "request_code", nullable = false)
    private String requestCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "request_type", nullable = false)
    private RequestType requestType;

    @Enumerated(EnumType.STRING)
    @Column(name = "request_status", nullable = false)
    private RequestStatus requestStatus;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Column(name = "due_at", nullable = false)
    private Instant dueAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    protected CustomerPrivacyRequest() {
    }

    public CustomerPrivacyRequest(String tenantId) {
        super(tenantId);
    }

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getRequestCode() { return requestCode; }
    public void setRequestCode(String requestCode) { this.requestCode = requestCode; }
    public RequestType getRequestType() { return requestType; }
    public void setRequestType(RequestType requestType) { this.requestType = requestType; }
    public RequestStatus getRequestStatus() { return requestStatus; }
    public void setRequestStatus(RequestStatus requestStatus) { this.requestStatus = requestStatus; }
    public Instant getReceivedAt() { return receivedAt; }
    public void setReceivedAt(Instant receivedAt) { this.receivedAt = receivedAt; }
    public Instant getDueAt() { return dueAt; }
    public void setDueAt(Instant dueAt) { this.dueAt = dueAt; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }

    public interface Repository extends GovernedRepository<CustomerPrivacyRequest> {
        java.util.Optional<CustomerPrivacyRequest> findByTenantIdAndRequestCode(String tenantId, String requestCode);
        java.util.List<CustomerPrivacyRequest> findByTenantIdAndCustomerId(String tenantId, Long customerId);
        java.util.List<CustomerPrivacyRequest> findByTenantIdAndRequestStatusInOrderByDueAtAsc(String tenantId, java.util.Collection<RequestStatus> statuses);
    }
}
