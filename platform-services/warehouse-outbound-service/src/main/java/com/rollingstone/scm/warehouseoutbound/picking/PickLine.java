package com.rollingstone.scm.warehouseoutbound.picking;

import java.math.BigDecimal;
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

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * Take expected_qty (base unit) of an item from one reserved inventory balance (balance_ref: location, lot, LPN) for
 * one outbound line. picked + short never exceed expected. OPEN -> PARTIALLY_PICKED -> PICKED (done, something
 * picked) or SHORT (done, nothing picked); CANCELLED.
 */
@Entity
@Table(name = "pick_line", catalog = "scm_picking_db")
public class PickLine extends GovernedEntity {

    public enum Status { OPEN, PARTIALLY_PICKED, PICKED, SHORT, CANCELLED }

    @Column(name = "work_id", nullable = false, updatable = false)
    private Long workId;

    @Column(name = "outbound_line_ref", nullable = false, updatable = false)
    private Long outboundLineRef;

    @Column(name = "outbound_order_ref", nullable = false, updatable = false)
    private Long outboundOrderRef;

    @Column(name = "order_line_number", nullable = false, updatable = false)
    private Integer orderLineNumber;

    @Column(name = "allocation_key", nullable = false, updatable = false, length = 64)
    private String allocationKey;

    @Column(name = "balance_ref", nullable = false, updatable = false)
    private Long balanceRef;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "owner_ref", nullable = false, updatable = false, length = 64)
    private String ownerRef;

    @Column(name = "location_ref", nullable = false, updatable = false, length = 64)
    private String locationRef;

    @Column(name = "lot_code", updatable = false, length = 64)
    private String lotCode;

    @Column(name = "lpn", updatable = false, length = 64)
    private String lpn;

    @Column(name = "serial_required", nullable = false, columnDefinition = "tinyint unsigned")
    private boolean serialRequired;

    @Column(name = "uom", nullable = false, updatable = false, length = 64)
    private String uom;

    @Column(name = "expected_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal expectedQty;

    @Column(name = "picked_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal pickedQty;

    @Column(name = "short_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal shortQty;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected PickLine() {
    }

    public PickLine(String tenantId, Long workId, Long outboundLineRef, Long outboundOrderRef, Integer orderLineNumber, String allocationKey, Long balanceRef, String itemRef, String ownerRef, String locationRef, String lotCode, String lpn, String uom, BigDecimal expectedQty) {
        super(tenantId);
        this.workId = workId;
        this.outboundLineRef = outboundLineRef;
        this.outboundOrderRef = outboundOrderRef;
        this.orderLineNumber = orderLineNumber;
        this.allocationKey = allocationKey;
        this.balanceRef = balanceRef;
        this.itemRef = itemRef;
        this.ownerRef = ownerRef;
        this.locationRef = locationRef;
        this.lotCode = lotCode;
        this.lpn = lpn;
        this.uom = uom;
        this.expectedQty = expectedQty;
    }

    public Long getWorkId() { return workId; }
    public Long getOutboundLineRef() { return outboundLineRef; }
    public Long getOutboundOrderRef() { return outboundOrderRef; }
    public Integer getOrderLineNumber() { return orderLineNumber; }
    public String getAllocationKey() { return allocationKey; }
    public Long getBalanceRef() { return balanceRef; }
    public String getItemRef() { return itemRef; }
    public String getOwnerRef() { return ownerRef; }
    public String getLocationRef() { return locationRef; }
    public String getLotCode() { return lotCode; }
    public String getLpn() { return lpn; }
    public boolean isSerialRequired() { return serialRequired; }
    public void setSerialRequired(boolean serialRequired) { this.serialRequired = serialRequired; }
    public String getUom() { return uom; }
    public BigDecimal getExpectedQty() { return expectedQty; }
    public BigDecimal getPickedQty() { return pickedQty; }
    public void setPickedQty(BigDecimal pickedQty) { this.pickedQty = pickedQty; }
    public BigDecimal getShortQty() { return shortQty; }
    public void setShortQty(BigDecimal shortQty) { this.shortQty = shortQty; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<PickLine> {
        List<PickLine> findByTenantIdAndWorkIdOrderById(String tenantId, Long workId);

        List<PickLine> findByTenantIdAndWorkIdInOrderById(String tenantId, Collection<Long> workIds);

        List<PickLine> findByTenantIdAndOutboundOrderRefOrderById(String tenantId, Long outboundOrderRef);

        Optional<PickLine> findByTenantIdAndId(String tenantId, Long id);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from PickLine e where e.id = :id")
        PickLine lockById(@Param("id") Long id);
    }
}
