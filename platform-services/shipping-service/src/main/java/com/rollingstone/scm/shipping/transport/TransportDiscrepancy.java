package com.rollingstone.scm.shipping.transport;

import java.time.Instant;
import java.util.List;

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
 * Packages that were not delivered as they left. OPEN until somebody says how it was settled.
 */
@Entity
@Table(name = "transport_discrepancy", catalog = "scm_transportation_execution_db")
public class TransportDiscrepancy extends GovernedEntity {

    public enum Type { DAMAGED, REFUSED, MISSING }

    public enum Status { OPEN, RESOLVED }

    @Column(name = "load_id", nullable = false, updatable = false)
    private Long loadId;

    @Column(name = "transport_shipment_id", nullable = false, updatable = false)
    private Long transportShipmentId;

    @Column(name = "pod_id", nullable = false, updatable = false)
    private Long podId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "discrepancy_type", nullable = false, updatable = false, length = 64)
    private Type discrepancyType;

    @Column(name = "packages", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer packages;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "resolution", length = 1000)
    private String resolution;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    protected TransportDiscrepancy() {
    }

    public TransportDiscrepancy(String tenantId, Long loadId, Long transportShipmentId, Long podId, Type discrepancyType, Integer packages) {
        super(tenantId);
        this.loadId = loadId;
        this.transportShipmentId = transportShipmentId;
        this.podId = podId;
        this.discrepancyType = discrepancyType;
        this.packages = packages;
    }

    public Long getLoadId() { return loadId; }
    public Long getTransportShipmentId() { return transportShipmentId; }
    public Long getPodId() { return podId; }
    public Type getDiscrepancyType() { return discrepancyType; }
    public Integer getPackages() { return packages; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getResolution() { return resolution; }
    public void setResolution(String resolution) { this.resolution = resolution; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }

    public interface Repository extends GovernedRepository<TransportDiscrepancy> {
        List<TransportDiscrepancy> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        boolean existsByTenantIdAndLoadIdAndStatus(String tenantId, Long loadId, Status status);
    }
}
