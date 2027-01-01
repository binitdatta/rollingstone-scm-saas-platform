package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * A customer return (RMA) of goods shipped on one order, with the policy terms that held when it was requested.
 * REQUESTED waits for an order manager; AUTHORIZED may arrive; RECEIVING: part of it arrived; RECEIVED: nothing more is
 * coming; CLOSED: everything graded, booked in inventory and refunded or decided.
 */
@Entity
@Table(name = "return_authorization", catalog = "scm_returns_db")
public class ReturnAuthorization extends GovernedEntity {

    public enum Status { REQUESTED, AUTHORIZED, REJECTED, CANCELLED, RECEIVING, RECEIVED, CLOSED }

    @Column(name = "rma_number", nullable = false, updatable = false, length = 64)
    private String rmaNumber;

    @Column(name = "order_ref", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "order_number", nullable = false, updatable = false, length = 64)
    private String orderNumber;

    @Column(name = "customer_ref", updatable = false, length = 64)
    private String customerRef;

    @Column(name = "policy_id", nullable = false, updatable = false)
    private Long policyId;

    @Column(name = "return_type", nullable = false, updatable = false, length = 64)
    private String returnType;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "owner_ref", nullable = false, updatable = false, length = 64)
    private String ownerRef;

    @Column(name = "currency_code", nullable = false, updatable = false, columnDefinition = "char(3)")
    private String currencyCode;

    @Column(name = "value_amount", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal valueAmount;

    @Column(name = "return_days", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer returnDays;

    @Column(name = "restocking_fee_pct", nullable = false, updatable = false, precision = 5, scale = 2)
    private BigDecimal restockingFeePct;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    @Column(name = "customer_policy_code", updatable = false, length = 64)
    private String customerPolicyCode;

    @Column(name = "closed_at")
    private Instant closedAt;

    protected ReturnAuthorization() {
    }

    public ReturnAuthorization(String tenantId, String rmaNumber, Long orderId, String orderNumber, String customerRef, Long policyId, String returnType, Instant requestedAt, String facilityRef, String ownerRef, String currencyCode, BigDecimal valueAmount, Integer returnDays, BigDecimal restockingFeePct, String comment, String customerPolicyCode) {
        super(tenantId);
        this.rmaNumber = rmaNumber;
        this.orderId = orderId;
        this.orderNumber = orderNumber;
        this.customerRef = customerRef;
        this.policyId = policyId;
        this.returnType = returnType;
        this.requestedAt = requestedAt;
        this.facilityRef = facilityRef;
        this.ownerRef = ownerRef;
        this.currencyCode = currencyCode;
        this.valueAmount = valueAmount;
        this.returnDays = returnDays;
        this.restockingFeePct = restockingFeePct;
        this.comment = comment;
        this.customerPolicyCode = customerPolicyCode;
    }

    public String getRmaNumber() { return rmaNumber; }
    public Long getOrderId() { return orderId; }
    public String getOrderNumber() { return orderNumber; }
    public String getCustomerRef() { return customerRef; }
    public Long getPolicyId() { return policyId; }
    public String getReturnType() { return returnType; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getRequestedAt() { return requestedAt; }
    public String getFacilityRef() { return facilityRef; }
    public String getOwnerRef() { return ownerRef; }
    public String getCurrencyCode() { return currencyCode; }
    public BigDecimal getValueAmount() { return valueAmount; }
    public Integer getReturnDays() { return returnDays; }
    public BigDecimal getRestockingFeePct() { return restockingFeePct; }
    public String getComment() { return comment; }
    public String getCustomerPolicyCode() { return customerPolicyCode; }
    public Instant getClosedAt() { return closedAt; }
    public void setClosedAt(Instant closedAt) { this.closedAt = closedAt; }

    public interface Repository extends GovernedRepository<ReturnAuthorization> {
        Optional<ReturnAuthorization> findByTenantIdAndRmaNumber(String tenantId, String rmaNumber);

        List<ReturnAuthorization> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        /** {id, orderId}: what to lock, without loading the return before it is locked. */
        @Query("select e.id, e.orderId from ReturnAuthorization e where e.tenantId = :tenantId and e.rmaNumber = :rma")
        List<Object[]> keys(@Param("tenantId") String tenantId, @Param("rma") String rma);

        @Query("select e.orderId from ReturnAuthorization e where e.id = :id")
        Long orderIdOf(@Param("id") Long id);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from ReturnAuthorization e where e.id = :id")
        ReturnAuthorization lockById(@Param("id") Long id);

        @Query("select e from ReturnAuthorization e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:facility is null or e.facilityRef = :facility)"
                + " and (:q is null or lower(e.rmaNumber) like :q or lower(e.orderNumber) like :q or lower(e.customerRef) like :q"
                + " or exists (select t.id from ReturnTransport t where t.tenantId = e.tenantId and t.authorizationId = e.id and lower(t.trackingNumber) like :q))"
                + " and (:work is null"
                + " or :work = 'APPROVE' and e.status = com.rollingstone.scm.ordermanagement.returns.ReturnAuthorization.Status.REQUESTED"
                + " or :work = 'RECEIVE' and e.status in (com.rollingstone.scm.ordermanagement.returns.ReturnAuthorization.Status.AUTHORIZED, com.rollingstone.scm.ordermanagement.returns.ReturnAuthorization.Status.RECEIVING)"
                + " or :work = 'GRADE' and exists (select l.id from ReturnReceiptLine l, ReturnReceipt r where l.tenantId = e.tenantId and r.id = l.receiptId and r.authorizationId = e.id"
                + "    and l.status = com.rollingstone.scm.ordermanagement.returns.ReturnReceiptLine.Status.IN_STOCK)"
                + " or :work = 'REFUND' and exists (select f.id from RefundRequest f where f.tenantId = e.tenantId and f.authorizationId = e.id"
                + "    and f.status = com.rollingstone.scm.ordermanagement.returns.RefundRequest.Status.PROPOSED)"
                + " or :work = 'FAILED' and exists (select c.id from ReturnCommand c where c.tenantId = e.tenantId and c.authorizationId = e.id"
                + "    and c.status = com.rollingstone.scm.ordermanagement.returns.ReturnCommand.Status.FAILED))")
        Page<ReturnAuthorization> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("facility") String facility,
                                         @Param("q") String q, @Param("work") String work, Pageable pageable);
    }
}
