package com.rollingstone.scm.shipping.shipment;

import java.time.Instant;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * What leaves one facility for one staged outbound order of warehouse-outbound-service: its packages (one per tote),
 * the parcel carrier service that carries them, the booking and labels, the manifest. Facility, owner (legal entity),
 * customer (destination_ref), carrier and carrier service by code. OPEN (packages to weigh, carrier to choose) ->
 * BOOKED (carrier simulator booked it, every package labelled) -> MANIFESTED (on the carrier's open manifest) ->
 * SHIPPED (the manifest was closed). Voiding a booking takes a BOOKED shipment back to OPEN.
 */
@Entity
@Table(name = "shipment")
public class Shipment extends GovernedEntity {

    public enum Status { OPEN, BOOKED, MANIFESTED, SHIPPED }

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "shipment_number", nullable = false, updatable = false, length = 100)
    private String shipmentNumber;

    @Column(name = "owner_ref", nullable = false, updatable = false, length = 64)
    private String ownerRef;

    @Column(name = "service_level", length = 64)
    private String serviceLevel;

    @Column(name = "carrier_ref", length = 64)
    private String carrierRef;

    @Column(name = "carrier_service_ref", length = 64)
    private String carrierServiceRef;

    @Column(name = "mode", nullable = false, length = 64)
    private String mode;

    @Column(name = "destination_type", nullable = false, length = 64)
    private String destinationType;

    @Column(name = "destination_ref", length = 64)
    private String destinationRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "ship_by")
    private Instant shipBy;

    @Column(name = "shipped_at")
    private Instant shippedAt;

    @Column(name = "comment", length = 1000)
    private String comment;

    protected Shipment() {
    }

    public Shipment(String tenantId, String facilityRef, String shipmentNumber, String ownerRef) {
        super(tenantId);
        this.facilityRef = facilityRef;
        this.shipmentNumber = shipmentNumber;
        this.ownerRef = ownerRef;
    }

    public String getFacilityRef() { return facilityRef; }
    public String getShipmentNumber() { return shipmentNumber; }
    public String getOwnerRef() { return ownerRef; }
    public String getServiceLevel() { return serviceLevel; }
    public void setServiceLevel(String serviceLevel) { this.serviceLevel = serviceLevel; }
    public String getCarrierRef() { return carrierRef; }
    public void setCarrierRef(String carrierRef) { this.carrierRef = carrierRef; }
    public String getCarrierServiceRef() { return carrierServiceRef; }
    public void setCarrierServiceRef(String carrierServiceRef) { this.carrierServiceRef = carrierServiceRef; }
    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }
    public String getDestinationType() { return destinationType; }
    public void setDestinationType(String destinationType) { this.destinationType = destinationType; }
    public String getDestinationRef() { return destinationRef; }
    public void setDestinationRef(String destinationRef) { this.destinationRef = destinationRef; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getShipBy() { return shipBy; }
    public void setShipBy(Instant shipBy) { this.shipBy = shipBy; }
    public Instant getShippedAt() { return shippedAt; }
    public void setShippedAt(Instant shippedAt) { this.shippedAt = shippedAt; }
    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }

    public interface Repository extends GovernedRepository<Shipment> {
        Optional<Shipment> findByTenantIdAndShipmentNumber(String tenantId, String shipmentNumber);

        Optional<Shipment> findByTenantIdAndId(String tenantId, Long id);

        long countByTenantId(String tenantId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndStatusAndMode(String tenantId, Status status, String mode);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from Shipment e where e.id = :id")
        Shipment lockById(@Param("id") Long id);
        @Query("select e from Shipment e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:mode is null or e.mode = :mode) and (:facility is null or e.facilityRef = :facility) and (:carrier is null or e.carrierRef = :carrier) and (:q is null or lower(e.shipmentNumber) like :q or lower(e.destinationRef) like :q)")
        Page<Shipment> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("mode") String mode, @Param("facility") String facility, @Param("carrier") String carrier, @Param("q") String q, Pageable pageable);
    }
}
