package com.rollingstone.scm.inbound.receiving;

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

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * One unloading at a dock for an inbound order. Lines are scanned while it is OPEN; confirming it records the stock
 * in inventory and the receipt on the purchase order through the command log (receipt_inventory_command).
 */
@Entity
@Table(name = "receipt")
public class Receipt extends GovernedEntity {

    public enum Status { OPEN, CONFIRMED, CANCELLED }

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "receipt_number", nullable = false, updatable = false, length = 64)
    private String receiptNumber;

    @Column(name = "appointment_ref")
    private Long appointmentRef;

    @Column(name = "dock_ref", length = 64)
    private String dockRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "opened_at", nullable = false, updatable = false)
    private Instant openedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    protected Receipt() {
    }

    public Receipt(String tenantId, Long orderId, String receiptNumber, Instant openedAt) {
        super(tenantId);
        this.orderId = orderId;
        this.receiptNumber = receiptNumber;
        this.openedAt = openedAt;
    }

    public Long getOrderId() { return orderId; }
    public String getReceiptNumber() { return receiptNumber; }
    public Long getAppointmentRef() { return appointmentRef; }
    public void setAppointmentRef(Long appointmentRef) { this.appointmentRef = appointmentRef; }
    public String getDockRef() { return dockRef; }
    public void setDockRef(String dockRef) { this.dockRef = dockRef; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getOpenedAt() { return openedAt; }
    public Instant getClosedAt() { return closedAt; }
    public void setClosedAt(Instant closedAt) { this.closedAt = closedAt; }

    public interface Repository extends GovernedRepository<Receipt> {
        Optional<Receipt> findByTenantIdAndReceiptNumber(String tenantId, String receiptNumber);

        List<Receipt> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);

        boolean existsByTenantIdAndOrderIdAndStatus(String tenantId, Long orderId, Status status);

        boolean existsByTenantIdAndOrderIdAndStatusNot(String tenantId, Long orderId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from Receipt e where e.id = :id")
        Receipt lockById(@Param("id") Long id);
        @Query("select e from Receipt e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:q is null or lower(e.receiptNumber) like :q)")
        Page<Receipt> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("q") String q, Pageable pageable);
    }
}
