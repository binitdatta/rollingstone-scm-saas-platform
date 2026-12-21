package com.rollingstone.scm.shipping.shipment;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * How much of a shipment line is in a package (base unit).
 */
@Entity
@Table(name = "shipment_package_line")
public class ShipmentPackageLine extends GovernedEntity {

    @Column(name = "package_id", nullable = false, updatable = false)
    private Long packageId;

    @Column(name = "line_id", nullable = false, updatable = false)
    private Long lineId;

    @Column(name = "qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal qty;

    protected ShipmentPackageLine() {
    }

    public ShipmentPackageLine(String tenantId, Long packageId, Long lineId, BigDecimal qty) {
        super(tenantId);
        this.packageId = packageId;
        this.lineId = lineId;
        this.qty = qty;
    }

    public Long getPackageId() { return packageId; }
    public Long getLineId() { return lineId; }
    public BigDecimal getQty() { return qty; }

    public interface Repository extends GovernedRepository<ShipmentPackageLine> {
        List<ShipmentPackageLine> findByTenantIdAndPackageIdInOrderById(String tenantId, java.util.Collection<Long> packageIds);
    }
}
