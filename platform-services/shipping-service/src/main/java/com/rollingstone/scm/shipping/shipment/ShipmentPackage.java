package com.rollingstone.scm.shipping.shipment;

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
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * One package of a shipment: a tote warehouse-outbound handed off (package_ref = its container id, package_code = its
 * barcode). The weight is entered at the pack bench. OPEN -> WEIGHED -> LABELED (booked) -> MANIFESTED -> SHIPPED.
 */
@Entity
@Table(name = "shipment_package")
public class ShipmentPackage extends GovernedEntity {

    public enum Status { OPEN, WEIGHED, LABELED, MANIFESTED, SHIPPED }

    @Column(name = "shipment_id", nullable = false, updatable = false)
    private Long shipmentId;

    @Column(name = "package_ref", nullable = false, updatable = false)
    private Long packageRef;

    @Column(name = "handling_unit_ref", updatable = false)
    private Long handlingUnitRef;

    @Column(name = "package_code", nullable = false, updatable = false, length = 100)
    private String packageCode;

    @Column(name = "weight", precision = 20, scale = 6)
    private BigDecimal weight;

    @Column(name = "weight_uom", length = 64)
    private String weightUom;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected ShipmentPackage() {
    }

    public ShipmentPackage(String tenantId, Long shipmentId, Long packageRef, Long handlingUnitRef, String packageCode) {
        super(tenantId);
        this.shipmentId = shipmentId;
        this.packageRef = packageRef;
        this.handlingUnitRef = handlingUnitRef;
        this.packageCode = packageCode;
    }

    public Long getShipmentId() { return shipmentId; }
    public Long getPackageRef() { return packageRef; }
    public Long getHandlingUnitRef() { return handlingUnitRef; }
    public String getPackageCode() { return packageCode; }
    public BigDecimal getWeight() { return weight; }
    public void setWeight(BigDecimal weight) { this.weight = weight; }
    public String getWeightUom() { return weightUom; }
    public void setWeightUom(String weightUom) { this.weightUom = weightUom; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<ShipmentPackage> {
        List<ShipmentPackage> findByTenantIdAndShipmentIdOrderById(String tenantId, Long shipmentId);

        Optional<ShipmentPackage> findByTenantIdAndShipmentIdAndPackageCode(String tenantId, Long shipmentId, String packageCode);

        Optional<ShipmentPackage> findByTenantIdAndId(String tenantId, Long id);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from ShipmentPackage e where e.id = :id")
        ShipmentPackage lockById(@Param("id") Long id);
    }
}
