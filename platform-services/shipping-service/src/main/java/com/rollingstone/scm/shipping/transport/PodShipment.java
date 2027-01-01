package com.rollingstone.scm.shipping.transport;

import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * What the receiver counted of one shipment: packages received (damaged ones included), refused and missing. Append-only.
 */
@Entity
@Table(name = "pod_shipment", catalog = "scm_transportation_execution_db")
public class PodShipment extends GovernedEntity {

    @Column(name = "pod_id", nullable = false, updatable = false)
    private Long podId;

    @Column(name = "transport_shipment_id", nullable = false, updatable = false)
    private Long transportShipmentId;

    @Column(name = "received_packages", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer receivedPackages;

    @Column(name = "damaged_packages", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer damagedPackages;

    @Column(name = "refused_packages", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer refusedPackages;

    @Column(name = "missing_packages", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer missingPackages;

    protected PodShipment() {
    }

    public PodShipment(String tenantId, Long podId, Long transportShipmentId, Integer receivedPackages, Integer damagedPackages, Integer refusedPackages, Integer missingPackages) {
        super(tenantId);
        this.podId = podId;
        this.transportShipmentId = transportShipmentId;
        this.receivedPackages = receivedPackages;
        this.damagedPackages = damagedPackages;
        this.refusedPackages = refusedPackages;
        this.missingPackages = missingPackages;
    }

    public Long getPodId() { return podId; }
    public Long getTransportShipmentId() { return transportShipmentId; }
    public Integer getReceivedPackages() { return receivedPackages; }
    public Integer getDamagedPackages() { return damagedPackages; }
    public Integer getRefusedPackages() { return refusedPackages; }
    public Integer getMissingPackages() { return missingPackages; }

    public interface Repository extends GovernedRepository<PodShipment> {
        List<PodShipment> findByTenantIdAndTransportShipmentIdInOrderById(String tenantId, Collection<Long> transportShipmentIds);
    }
}
