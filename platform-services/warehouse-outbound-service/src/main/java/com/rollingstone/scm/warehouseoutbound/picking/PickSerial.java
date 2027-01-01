package com.rollingstone.scm.warehouseoutbound.picking;

import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * One serial-numbered unit of a pick. PICKED while it is in the tote and inventory has not booked it out yet (the database
 * lets a unit be PICKED once only), ISSUED afterwards.
 */
@Entity
@Table(name = "pick_serial", catalog = "scm_picking_db")
public class PickSerial extends GovernedEntity {

    public enum Status { PICKED, ISSUED }

    @Column(name = "confirmation_id", nullable = false, updatable = false)
    private Long confirmationId;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "owner_ref", nullable = false, updatable = false, length = 64)
    private String ownerRef;

    @Column(name = "serial_number", nullable = false, updatable = false, length = 255)
    private String serialNumber;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected PickSerial() {
    }

    public PickSerial(String tenantId, Long confirmationId, String itemRef, String ownerRef, String serialNumber) {
        super(tenantId);
        this.confirmationId = confirmationId;
        this.itemRef = itemRef;
        this.ownerRef = ownerRef;
        this.serialNumber = serialNumber;
    }

    public Long getConfirmationId() { return confirmationId; }
    public String getItemRef() { return itemRef; }
    public String getOwnerRef() { return ownerRef; }
    public String getSerialNumber() { return serialNumber; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<PickSerial> {
        List<PickSerial> findByTenantIdAndConfirmationIdOrderById(String tenantId, Long confirmationId);

        List<PickSerial> findByTenantIdAndConfirmationIdInOrderById(String tenantId, Collection<Long> confirmationIds);

        List<PickSerial> findByTenantIdAndOwnerRefAndItemRefAndStatusAndSerialNumberIn(String tenantId, String ownerRef, String itemRef, Status status,
                                                                                       Collection<String> serialNumbers);
    }
}
