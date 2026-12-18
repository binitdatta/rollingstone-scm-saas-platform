package com.rollingstone.scm.inventory.stock;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/**
 * One serial-numbered unit of a serial-controlled item (item-service: serialControlled) and the balance it is on.
 * IN_STOCK units are on a balance; ISSUED and ADJUSTED_OUT units have left (balance cleared) and can be received again.
 */
@Entity
@Table(name = "serial_stock")
public class SerialStock extends GovernedEntity {

    public static final String IN_STOCK = "IN_STOCK";
    public static final String ISSUED = "ISSUED";
    public static final String ADJUSTED_OUT = "ADJUSTED_OUT";

    @Column(name = "owner_id", nullable = false, updatable = false)
    private Long ownerId;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "serial_number", nullable = false, updatable = false, length = 200)
    private String serialNumber;

    @Column(name = "balance_id")
    private Long balanceId;

    @Column(name = "facility_ref", nullable = false, length = 64)
    private String facilityRef;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    protected SerialStock() {
    }

    public SerialStock(String tenantId, Long ownerId, String itemRef, String serialNumber) {
        super(tenantId);
        this.ownerId = ownerId;
        this.itemRef = itemRef;
        this.serialNumber = serialNumber;
    }

    public Long getOwnerId() { return ownerId; }
    public String getItemRef() { return itemRef; }
    public String getSerialNumber() { return serialNumber; }
    public Long getBalanceId() { return balanceId; }
    public String getFacilityRef() { return facilityRef; }
    public String getStatus() { return status; }

    public void place(StockBalance balance) {
        this.balanceId = balance.getId();
        this.facilityRef = balance.getFacilityRef();
        this.status = IN_STOCK;
    }

    public void leave(String status) {
        this.balanceId = null;
        this.status = status;
    }

    public interface Repository extends GovernedRepository<SerialStock> {
        Optional<SerialStock> findByTenantIdAndOwnerIdAndItemRefAndSerialNumber(String tenantId, Long ownerId, String itemRef, String serialNumber);

        List<SerialStock> findByTenantIdAndOwnerIdAndItemRefAndSerialNumberIn(String tenantId, Long ownerId, String itemRef,
                                                                             Collection<String> serialNumbers);

        List<SerialStock> findByTenantIdAndBalanceIdOrderBySerialNumber(String tenantId, Long balanceId);

        List<SerialStock> findByTenantIdAndSerialNumber(String tenantId, String serialNumber);

        long countByTenantIdAndBalanceId(String tenantId, Long balanceId);
    }
}
