package com.rollingstone.scm.ordermanagement.order;

import java.time.Instant;
import java.time.LocalDate;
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
 * What one facility is asked to ship for an order: the reserved quantities of one delivery group, released to the
 * warehouse. warehouse-outbound-service picks and ships it and reports back (picked, short, shipped).
 */
@Entity
@Table(name = "fulfillment_order")
public class FulfillmentOrder extends GovernedEntity {

    public enum Status { RELEASED, PARTIALLY_SHIPPED, SHIPPED, CANCELLED }

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "fulfillment_number", nullable = false, updatable = false, length = 64)
    private String fulfillmentNumber;

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "fulfillment_method", nullable = false, updatable = false, length = 64)
    private String fulfillmentMethod;

    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "release_at")
    private Instant releaseAt;

    @Column(name = "promise_at")
    private Instant promiseAt;

    @Column(name = "delivered_on")
    private LocalDate deliveredOn;

    @Column(name = "received_by", length = 200)
    private String receivedBy;

    @Column(name = "delivery_note", length = 500)
    private String deliveryNote;

    protected FulfillmentOrder() {
    }

    public FulfillmentOrder(String tenantId, Long orderId, String fulfillmentNumber, String facilityRef, String fulfillmentMethod, Long groupId) {
        super(tenantId);
        this.orderId = orderId;
        this.fulfillmentNumber = fulfillmentNumber;
        this.facilityRef = facilityRef;
        this.fulfillmentMethod = fulfillmentMethod;
        this.groupId = groupId;
    }

    public Long getOrderId() { return orderId; }
    public String getFulfillmentNumber() { return fulfillmentNumber; }
    public String getFacilityRef() { return facilityRef; }
    public String getFulfillmentMethod() { return fulfillmentMethod; }
    public Long getGroupId() { return groupId; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getReleaseAt() { return releaseAt; }
    public void setReleaseAt(Instant releaseAt) { this.releaseAt = releaseAt; }
    public Instant getPromiseAt() { return promiseAt; }
    public void setPromiseAt(Instant promiseAt) { this.promiseAt = promiseAt; }
    public LocalDate getDeliveredOn() { return deliveredOn; }
    public void setDeliveredOn(LocalDate deliveredOn) { this.deliveredOn = deliveredOn; }
    public String getReceivedBy() { return receivedBy; }
    public void setReceivedBy(String receivedBy) { this.receivedBy = receivedBy; }
    public String getDeliveryNote() { return deliveryNote; }
    public void setDeliveryNote(String deliveryNote) { this.deliveryNote = deliveryNote; }

    public interface Repository extends GovernedRepository<FulfillmentOrder> {
        Optional<FulfillmentOrder> findByTenantIdAndFulfillmentNumber(String tenantId, String fulfillmentNumber);

        List<FulfillmentOrder> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndOrderId(String tenantId, Long orderId);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from FulfillmentOrder e where e.id = :id")
        FulfillmentOrder lockById(@Param("id") Long id);
        @Query("select e from FulfillmentOrder e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:facility is null or e.facilityRef = :facility) and (:q is null or lower(e.fulfillmentNumber) like :q)")
        Page<FulfillmentOrder> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("facility") String facility, @Param("q") String q, Pageable pageable);
    }
}
