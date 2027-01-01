package com.rollingstone.scm.shipping.transport;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * A package somebody scanned onto the truck.
 */
@Entity
@Table(name = "load_package", catalog = "scm_transportation_execution_db")
public class LoadPackage extends GovernedEntity {

    @Column(name = "load_id", nullable = false, updatable = false)
    private Long loadId;

    @Column(name = "transport_shipment_id", nullable = false, updatable = false)
    private Long transportShipmentId;

    @Column(name = "package_ref", nullable = false, updatable = false)
    private Long packageRef;

    @Column(name = "package_code", nullable = false, updatable = false, length = 100)
    private String packageCode;

    @Column(name = "loaded_at", nullable = false, updatable = false)
    private Instant loadedAt;

    protected LoadPackage() {
    }

    public LoadPackage(String tenantId, Long loadId, Long transportShipmentId, Long packageRef, String packageCode, Instant loadedAt) {
        super(tenantId);
        this.loadId = loadId;
        this.transportShipmentId = transportShipmentId;
        this.packageRef = packageRef;
        this.packageCode = packageCode;
        this.loadedAt = loadedAt;
    }

    public Long getLoadId() { return loadId; }
    public Long getTransportShipmentId() { return transportShipmentId; }
    public Long getPackageRef() { return packageRef; }
    public String getPackageCode() { return packageCode; }
    public Instant getLoadedAt() { return loadedAt; }

    public interface Repository extends GovernedRepository<LoadPackage> {
        List<LoadPackage> findByTenantIdAndLoadIdOrderById(String tenantId, Long loadId);
    }
}
