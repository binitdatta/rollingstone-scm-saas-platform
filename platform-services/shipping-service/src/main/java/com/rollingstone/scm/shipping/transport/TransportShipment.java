package com.rollingstone.scm.shipping.transport;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * A shipment on a load. A shipment is on one load at a time (the database enforces it); REMOVED when it was taken off or the load was cancelled.
 */
@Entity
@Table(name = "transport_shipment", catalog = "scm_transportation_execution_db")
public class TransportShipment extends GovernedEntity {

    public enum Status { ON_LOAD, IN_TRANSIT, DELIVERED, REMOVED }

    @Column(name = "load_id", nullable = false, updatable = false)
    private Long loadId;

    @Column(name = "stop_id", nullable = false, updatable = false)
    private Long stopId;

    @Column(name = "shipment_ref", nullable = false, updatable = false)
    private Long shipmentId;

    @Column(name = "shipment_number", nullable = false, updatable = false, length = 64)
    private String shipmentNumber;

    @Column(name = "order_number", nullable = false, updatable = false, length = 64)
    private String orderNumber;

    @Column(name = "package_count", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer packageCount;

    @Column(name = "source_domain", nullable = false, updatable = false, length = 64)
    private String sourceDomain;

    @Column(name = "weight_kg", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal weightKg;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected TransportShipment() {
    }

    public TransportShipment(String tenantId, Long loadId, Long stopId, Long shipmentId, String shipmentNumber, String orderNumber, Integer packageCount, String sourceDomain, BigDecimal weightKg) {
        super(tenantId);
        this.loadId = loadId;
        this.stopId = stopId;
        this.shipmentId = shipmentId;
        this.shipmentNumber = shipmentNumber;
        this.orderNumber = orderNumber;
        this.packageCount = packageCount;
        this.sourceDomain = sourceDomain;
        this.weightKg = weightKg;
    }

    public Long getLoadId() { return loadId; }
    public Long getStopId() { return stopId; }
    public Long getShipmentId() { return shipmentId; }
    public String getShipmentNumber() { return shipmentNumber; }
    public String getOrderNumber() { return orderNumber; }
    public Integer getPackageCount() { return packageCount; }
    public String getSourceDomain() { return sourceDomain; }
    public BigDecimal getWeightKg() { return weightKg; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<TransportShipment> {
        List<TransportShipment> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);

        Optional<TransportShipment> findFirstByTenantIdAndShipmentIdAndStatusNot(String tenantId, Long shipmentId, Status status);
    }
}
