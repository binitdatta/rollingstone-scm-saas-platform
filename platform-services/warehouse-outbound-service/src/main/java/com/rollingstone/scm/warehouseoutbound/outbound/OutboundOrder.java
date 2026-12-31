package com.rollingstone.scm.warehouseoutbound.outbound;

import java.time.Instant;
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

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * What one facility must ship for one released fulfillment order of order-management-service (fulfillment_ref = its
 * fulfillment number, source_command_id = the hand-off's command id, so a redelivered FulfillmentReleased event is
 * recognised). Owner = the selling legal entity, also the inventory owner of the reserved stock. RECEIVED -> RELEASED
 * (pick run built) -> PICKING -> PICKED -> STAGED (every picked container handed off) -> SHIPPED (shipping-service
 * closed the manifest it was on); SHORTED when nothing could be picked; CANCELLED.
 */
@Entity
@Table(name = "outbound_order")
public class OutboundOrder extends GovernedEntity {

    public enum Status { RECEIVED, RELEASED, PICKING, PICKED, STAGED, SHIPPED, SHORTED, CANCELLED }

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "owner_ref", nullable = false, updatable = false, length = 64)
    private String ownerRef;

    @Column(name = "outbound_number", nullable = false, updatable = false, length = 64)
    private String outboundNumber;

    @Column(name = "source_order_ref", nullable = false, updatable = false, length = 64)
    private String sourceOrderRef;

    @Column(name = "source_command_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] sourceCommandId;

    @Column(name = "service_level", length = 64)
    private String serviceLevel;

    @Column(name = "source_system", nullable = false, updatable = false, length = 64)
    private String sourceSystem;

    @Column(name = "fulfillment_ref", nullable = false, updatable = false, length = 64)
    private String fulfillmentRef;

    @Column(name = "order_type", nullable = false, updatable = false, length = 64)
    private String orderType;

    @Column(name = "channel_code", nullable = false, length = 64)
    private String channelCode;

    @Column(name = "destination_type", nullable = false, length = 64)
    private String destinationType;

    @Column(name = "destination_ref", length = 64)
    private String destinationRef;

    @Column(name = "priority", nullable = false)
    private Integer priority;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "ship_by")
    private Instant shipBy;

    @Column(name = "delivery_by")
    private Instant deliveryBy;

    @Column(name = "partial_allowed", nullable = false, columnDefinition = "tinyint unsigned")
    private boolean partialAllowed;

    @Column(name = "comment", length = 1000)
    private String comment;

    protected OutboundOrder() {
    }

    public OutboundOrder(String tenantId, String facilityRef, String ownerRef, String outboundNumber, String sourceOrderRef, byte[] sourceCommandId, String sourceSystem, String fulfillmentRef, String orderType) {
        super(tenantId);
        this.facilityRef = facilityRef;
        this.ownerRef = ownerRef;
        this.outboundNumber = outboundNumber;
        this.sourceOrderRef = sourceOrderRef;
        this.sourceCommandId = sourceCommandId;
        this.sourceSystem = sourceSystem;
        this.fulfillmentRef = fulfillmentRef;
        this.orderType = orderType;
    }

    public String getFacilityRef() { return facilityRef; }
    public String getOwnerRef() { return ownerRef; }
    public String getOutboundNumber() { return outboundNumber; }
    public String getSourceOrderRef() { return sourceOrderRef; }
    public byte[] getSourceCommandId() { return sourceCommandId; }
    public String getServiceLevel() { return serviceLevel; }
    public void setServiceLevel(String serviceLevel) { this.serviceLevel = serviceLevel; }
    public String getSourceSystem() { return sourceSystem; }
    public String getFulfillmentRef() { return fulfillmentRef; }
    public String getOrderType() { return orderType; }
    public String getChannelCode() { return channelCode; }
    public void setChannelCode(String channelCode) { this.channelCode = channelCode; }
    public String getDestinationType() { return destinationType; }
    public void setDestinationType(String destinationType) { this.destinationType = destinationType; }
    public String getDestinationRef() { return destinationRef; }
    public void setDestinationRef(String destinationRef) { this.destinationRef = destinationRef; }
    public Integer getPriority() { return priority; }
    public void setPriority(Integer priority) { this.priority = priority; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getShipBy() { return shipBy; }
    public void setShipBy(Instant shipBy) { this.shipBy = shipBy; }
    public Instant getDeliveryBy() { return deliveryBy; }
    public void setDeliveryBy(Instant deliveryBy) { this.deliveryBy = deliveryBy; }
    public boolean isPartialAllowed() { return partialAllowed; }
    public void setPartialAllowed(boolean partialAllowed) { this.partialAllowed = partialAllowed; }
    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }

    public interface Repository extends GovernedRepository<OutboundOrder> {
        Optional<OutboundOrder> findByTenantIdAndOutboundNumber(String tenantId, String outboundNumber);

        Optional<OutboundOrder> findByTenantIdAndId(String tenantId, Long id);

        Optional<OutboundOrder> findByTenantIdAndSourceCommandId(String tenantId, byte[] sourceCommandId);

        Optional<OutboundOrder> findByTenantIdAndSourceSystemAndFulfillmentRef(String tenantId, String sourceSystem, String fulfillmentRef);

        long countByTenantId(String tenantId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndFacilityRefAndStatus(String tenantId, String facilityRef, Status status);

        /** [facility, how many, the oldest, the first ship-by] of the orders with a status. */
        @Query("select e.facilityRef, count(e), min(e.createdAt), min(e.shipBy) from OutboundOrder e where e.tenantId = :tenantId and e.status = :status group by e.facilityRef order by e.facilityRef")
        java.util.List<Object[]> waitingByFacility(@Param("tenantId") String tenantId, @Param("status") Status status);

        /** Due before {@code due} first, then by priority, ship-by and age. */
        @Query("select e from OutboundOrder e where e.tenantId = :tenantId and e.facilityRef = :facility and e.status = :status order by case when e.shipBy is not null and e.shipBy <= :due then 0 else 1 end, e.priority, case when e.shipBy is null then 1 else 0 end, e.shipBy, e.id")
        java.util.List<OutboundOrder> mostUrgent(@Param("tenantId") String tenantId, @Param("facility") String facility, @Param("status") Status status, @Param("due") java.time.Instant due, Pageable pageable);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from OutboundOrder e where e.id = :id")
        OutboundOrder lockById(@Param("id") Long id);
        @Query("select e from OutboundOrder e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:facility is null or e.facilityRef = :facility) and (:q is null or lower(e.outboundNumber) like :q or lower(e.sourceOrderRef) like :q or lower(e.fulfillmentRef) like :q or lower(e.destinationRef) like :q)")
        Page<OutboundOrder> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("facility") String facility, @Param("q") String q, Pageable pageable);
    }
}
