package com.rollingstone.scm.shipping.transport;

import java.time.LocalDate;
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
 * One delivery address of a load, in driving order. CANCELLED when its last shipment was taken off the load.
 */
@Entity
@Table(name = "load_stop", catalog = "scm_transportation_execution_db")
public class LoadStop extends GovernedEntity {

    public enum Status { PLANNED, DELIVERED, CANCELLED }

    @Column(name = "load_id", nullable = false, updatable = false)
    private Long loadId;

    @Column(name = "stop_number", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer stopNumber;

    @Column(name = "address_snapshot", nullable = false, updatable = false, columnDefinition = "json")
    private String addressSnapshot;

    @Column(name = "delivered_on")
    private LocalDate deliveredOn;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected LoadStop() {
    }

    public LoadStop(String tenantId, Long loadId, Integer stopNumber, String addressSnapshot) {
        super(tenantId);
        this.loadId = loadId;
        this.stopNumber = stopNumber;
        this.addressSnapshot = addressSnapshot;
    }

    public Long getLoadId() { return loadId; }
    public Integer getStopNumber() { return stopNumber; }
    public String getAddressSnapshot() { return addressSnapshot; }
    public LocalDate getDeliveredOn() { return deliveredOn; }
    public void setDeliveredOn(LocalDate deliveredOn) { this.deliveredOn = deliveredOn; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<LoadStop> {
        List<LoadStop> findByTenantIdAndLoadIdOrderByStopNumber(String tenantId, Long loadId);
    }
}
