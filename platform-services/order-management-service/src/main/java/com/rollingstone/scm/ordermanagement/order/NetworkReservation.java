package com.rollingstone.scm.ordermanagement.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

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
 * Stock reserved for one order line and delivery group, mirroring one allocation in inventory-service (reservation_key
 * = its allocationKey). Quantities in the item's base unit. PENDING until inventory answers; ALLOCATED,
 * PARTIALLY_ALLOCATED (the rest is backordered) or NOT_AVAILABLE (all backordered); RELEASED / ISSUED afterwards.
 */
@Entity
@Table(name = "network_reservation")
public class NetworkReservation extends GovernedEntity {

    public enum Status { PENDING, ALLOCATED, PARTIALLY_ALLOCATED, NOT_AVAILABLE, RELEASED, ISSUED, FAILED }

    @Column(name = "order_line_id", nullable = false, updatable = false)
    private Long orderLineId;

    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "owner_ref", nullable = false, updatable = false, length = 64)
    private String ownerRef;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "base_uom_code", length = 64)
    private String baseUomCode;

    @Column(name = "requested_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal requestedQty;

    @Column(name = "position_id")
    private Long positionId;

    @Column(name = "reservation_key", nullable = false, updatable = false, length = 64)
    private String reservationKey;

    @Column(name = "reserved_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal reservedQty;

    @Column(name = "released_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal releasedQty;

    @Column(name = "transferred_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal transferredQty;

    @Column(name = "issued_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal issuedQty;

    @Column(name = "inventory_allocation_ref")
    private Long inventoryAllocationRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "expires_at")
    private Instant expiresAt;

    protected NetworkReservation() {
    }

    public NetworkReservation(String tenantId, Long orderLineId, Long groupId, String facilityRef, String ownerRef, String itemRef, String baseUomCode, BigDecimal requestedQty, String reservationKey) {
        super(tenantId);
        this.orderLineId = orderLineId;
        this.groupId = groupId;
        this.facilityRef = facilityRef;
        this.ownerRef = ownerRef;
        this.itemRef = itemRef;
        this.baseUomCode = baseUomCode;
        this.requestedQty = requestedQty;
        this.reservationKey = reservationKey;
    }

    public Long getOrderLineId() { return orderLineId; }
    public Long getGroupId() { return groupId; }
    public String getFacilityRef() { return facilityRef; }
    public String getOwnerRef() { return ownerRef; }
    public String getItemRef() { return itemRef; }
    public String getBaseUomCode() { return baseUomCode; }
    public void setBaseUomCode(String baseUomCode) { this.baseUomCode = baseUomCode; }
    public BigDecimal getRequestedQty() { return requestedQty; }
    public Long getPositionId() { return positionId; }
    public void setPositionId(Long positionId) { this.positionId = positionId; }
    public String getReservationKey() { return reservationKey; }
    public BigDecimal getReservedQty() { return reservedQty; }
    public void setReservedQty(BigDecimal reservedQty) { this.reservedQty = reservedQty; }
    public BigDecimal getReleasedQty() { return releasedQty; }
    public void setReleasedQty(BigDecimal releasedQty) { this.releasedQty = releasedQty; }
    public BigDecimal getTransferredQty() { return transferredQty; }
    public void setTransferredQty(BigDecimal transferredQty) { this.transferredQty = transferredQty; }
    public BigDecimal getIssuedQty() { return issuedQty; }
    public void setIssuedQty(BigDecimal issuedQty) { this.issuedQty = issuedQty; }
    public Long getInventoryAllocationRef() { return inventoryAllocationRef; }
    public void setInventoryAllocationRef(Long inventoryAllocationRef) { this.inventoryAllocationRef = inventoryAllocationRef; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }

    public interface Repository extends GovernedRepository<NetworkReservation> {
        List<NetworkReservation> findByTenantIdAndOrderLineIdInOrderById(String tenantId, Collection<Long> orderLineIds);

        List<NetworkReservation> findByTenantIdAndOrderLineIdOrderById(String tenantId, Long orderLineId);

        Optional<NetworkReservation> findByTenantIdAndReservationKey(String tenantId, String reservationKey);

        long countByTenantIdAndOrderLineId(String tenantId, Long orderLineId);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from NetworkReservation e where e.id = :id")
        NetworkReservation lockById(@Param("id") Long id);
    }
}
