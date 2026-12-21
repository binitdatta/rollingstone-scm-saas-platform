package com.rollingstone.scm.ordermanagement.order;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * Lines that ship together: from which facility (ship_from_facility_ref, where the stock is reserved), how
 * (fulfillment method, service level), when (requested window) and, for store delivery, to which facility.
 */
@Entity
@Table(name = "order_delivery_group")
public class OrderDeliveryGroup extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "group_number", nullable = false, updatable = false)
    private Integer groupNumber;

    @Column(name = "ship_from_facility_ref", nullable = false, length = 64)
    private String shipFromFacilityRef;

    @Column(name = "fulfillment_method", nullable = false, length = 64)
    private String fulfillmentMethod;

    @Column(name = "destination_facility_ref", length = 64)
    private String destinationFacilityRef;

    @Column(name = "requested_start")
    private Instant requestedStart;

    @Column(name = "requested_end")
    private Instant requestedEnd;

    @Column(name = "service_level", nullable = false, length = 64)
    private String serviceLevel;

    protected OrderDeliveryGroup() {
    }

    public OrderDeliveryGroup(String tenantId, Long orderId, Integer groupNumber) {
        super(tenantId);
        this.orderId = orderId;
        this.groupNumber = groupNumber;
    }

    public Long getOrderId() { return orderId; }
    public Integer getGroupNumber() { return groupNumber; }
    public String getShipFromFacilityRef() { return shipFromFacilityRef; }
    public void setShipFromFacilityRef(String shipFromFacilityRef) { this.shipFromFacilityRef = shipFromFacilityRef; }
    public String getFulfillmentMethod() { return fulfillmentMethod; }
    public void setFulfillmentMethod(String fulfillmentMethod) { this.fulfillmentMethod = fulfillmentMethod; }
    public String getDestinationFacilityRef() { return destinationFacilityRef; }
    public void setDestinationFacilityRef(String destinationFacilityRef) { this.destinationFacilityRef = destinationFacilityRef; }
    public Instant getRequestedStart() { return requestedStart; }
    public void setRequestedStart(Instant requestedStart) { this.requestedStart = requestedStart; }
    public Instant getRequestedEnd() { return requestedEnd; }
    public void setRequestedEnd(Instant requestedEnd) { this.requestedEnd = requestedEnd; }
    public String getServiceLevel() { return serviceLevel; }
    public void setServiceLevel(String serviceLevel) { this.serviceLevel = serviceLevel; }

    public interface Repository extends GovernedRepository<OrderDeliveryGroup> {
        List<OrderDeliveryGroup> findByTenantIdAndOrderIdOrderByGroupNumber(String tenantId, Long orderId);

        Optional<OrderDeliveryGroup> findByTenantIdAndId(String tenantId, Long id);
    }
}
