package com.rollingstone.scm.shipping.shipment;

import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * Where a shipment goes (SHIP_TO), as warehouse-outbound sent it: a JSON snapshot (name, line1, city, postalCode ...).
 */
@Entity
@Table(name = "shipment_address")
public class ShipmentAddress extends GovernedEntity {

    @Column(name = "shipment_id", nullable = false, updatable = false)
    private Long shipmentId;

    @Column(name = "address_type", nullable = false, updatable = false, length = 64)
    private String addressType;

    @Column(name = "address_snapshot", nullable = false, columnDefinition = "json")
    private String addressSnapshot;

    protected ShipmentAddress() {
    }

    public ShipmentAddress(String tenantId, Long shipmentId, String addressType) {
        super(tenantId);
        this.shipmentId = shipmentId;
        this.addressType = addressType;
    }

    public Long getShipmentId() { return shipmentId; }
    public String getAddressType() { return addressType; }
    public String getAddressSnapshot() { return addressSnapshot; }
    public void setAddressSnapshot(String addressSnapshot) { this.addressSnapshot = addressSnapshot; }

    public interface Repository extends GovernedRepository<ShipmentAddress> {
        List<ShipmentAddress> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);
    }
}
