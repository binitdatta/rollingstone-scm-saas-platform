package com.rollingstone.scm.shipping.shipment;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * Something on a shipment a supervisor must look at (the carrier refused a booking ...). OPEN until RESOLVED.
 */
@Entity
@Table(name = "shipping_exception")
public class ShippingException extends GovernedEntity {

    public enum Status { OPEN, RESOLVED }

    @Column(name = "shipment_id", nullable = false, updatable = false)
    private Long shipmentId;

    @Column(name = "package_id", updatable = false)
    private Long packageId;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "detail", nullable = false, updatable = false, length = 1000)
    private String detail;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    protected ShippingException() {
    }

    public ShippingException(String tenantId, Long shipmentId, Long packageId, String reasonCode, String detail) {
        super(tenantId);
        this.shipmentId = shipmentId;
        this.packageId = packageId;
        this.reasonCode = reasonCode;
        this.detail = detail;
    }

    public Long getShipmentId() { return shipmentId; }
    public Long getPackageId() { return packageId; }
    public String getReasonCode() { return reasonCode; }
    public String getDetail() { return detail; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }

    public interface Repository extends GovernedRepository<ShippingException> {
        List<ShippingException> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);

        List<ShippingException> findByTenantIdAndShipmentIdAndStatus(String tenantId, Long shipmentId, Status status);

        long countByTenantIdAndStatus(String tenantId, Status status);

        Page<ShippingException> findByTenantIdAndStatus(String tenantId, Status status, Pageable pageable);
    }
}
