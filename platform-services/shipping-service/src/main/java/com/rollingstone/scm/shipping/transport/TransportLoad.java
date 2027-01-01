package com.rollingstone.scm.shipping.transport;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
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
 * One truck (or a part of one) that takes shipments of a facility to one delivery area. PLANNED: no carrier yet; TENDERED: offered,
 * waiting for the answer; BOOKED: a carrier accepted; LOADING: packages are on the truck; IN_TRANSIT; DELIVERED: every stop signed;
 * CLOSED: nothing open and the freight invoice approved; CANCELLED.
 */
@Entity
@Table(name = "transport_load", catalog = "scm_transportation_execution_db")
public class TransportLoad extends GovernedEntity {

    public enum Status { PLANNED, TENDERED, BOOKED, LOADING, IN_TRANSIT, DELIVERED, CLOSED, CANCELLED }

    @Column(name = "load_number", nullable = false, updatable = false, length = 64)
    private String loadNumber;

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "destination_zone", nullable = false, updatable = false, length = 64)
    private String destinationZone;

    @Column(name = "mode", length = 64)
    private String mode;

    @Column(name = "carrier_ref", length = 64)
    private String carrierRef;

    @Column(name = "carrier_service_ref", length = 64)
    private String carrierServiceRef;

    @Column(name = "carrier_reference", length = 100)
    private String carrierReference;

    @Column(name = "agreed_cost", precision = 20, scale = 6)
    private BigDecimal agreedCost;

    @Column(name = "currency", columnDefinition = "char(3)")
    private String currency;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "weight_kg", nullable = false, precision = 20, scale = 6)
    private BigDecimal weightKg;

    @Column(name = "pallet_count", columnDefinition = "int unsigned")
    private Integer palletCount;

    @Column(name = "planned_pickup", nullable = false)
    private LocalDate plannedPickup;

    @Column(name = "planned_delivery")
    private LocalDate plannedDelivery;

    @Column(name = "expected_delivery")
    private LocalDate expectedDelivery;

    @Column(name = "delivered_on")
    private LocalDate deliveredOn;

    @Column(name = "departed_at")
    private Instant departedAt;

    @Column(name = "trailer_number", length = 64)
    private String trailerNumber;

    @Column(name = "seal_number", length = 64)
    private String sealNumber;

    protected TransportLoad() {
    }

    public TransportLoad(String tenantId, String loadNumber, String facilityRef, String destinationZone) {
        super(tenantId);
        this.loadNumber = loadNumber;
        this.facilityRef = facilityRef;
        this.destinationZone = destinationZone;
    }

    public String getLoadNumber() { return loadNumber; }
    public String getFacilityRef() { return facilityRef; }
    public String getDestinationZone() { return destinationZone; }
    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }
    public String getCarrierRef() { return carrierRef; }
    public void setCarrierRef(String carrierRef) { this.carrierRef = carrierRef; }
    public String getCarrierServiceRef() { return carrierServiceRef; }
    public void setCarrierServiceRef(String carrierServiceRef) { this.carrierServiceRef = carrierServiceRef; }
    public String getCarrierReference() { return carrierReference; }
    public void setCarrierReference(String carrierReference) { this.carrierReference = carrierReference; }
    public BigDecimal getAgreedCost() { return agreedCost; }
    public void setAgreedCost(BigDecimal agreedCost) { this.agreedCost = agreedCost; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public BigDecimal getWeightKg() { return weightKg; }
    public void setWeightKg(BigDecimal weightKg) { this.weightKg = weightKg; }
    public Integer getPalletCount() { return palletCount; }
    public void setPalletCount(Integer palletCount) { this.palletCount = palletCount; }
    public LocalDate getPlannedPickup() { return plannedPickup; }
    public void setPlannedPickup(LocalDate plannedPickup) { this.plannedPickup = plannedPickup; }
    public LocalDate getPlannedDelivery() { return plannedDelivery; }
    public void setPlannedDelivery(LocalDate plannedDelivery) { this.plannedDelivery = plannedDelivery; }
    public LocalDate getExpectedDelivery() { return expectedDelivery; }
    public void setExpectedDelivery(LocalDate expectedDelivery) { this.expectedDelivery = expectedDelivery; }
    public LocalDate getDeliveredOn() { return deliveredOn; }
    public void setDeliveredOn(LocalDate deliveredOn) { this.deliveredOn = deliveredOn; }
    public Instant getDepartedAt() { return departedAt; }
    public void setDepartedAt(Instant departedAt) { this.departedAt = departedAt; }
    public String getTrailerNumber() { return trailerNumber; }
    public void setTrailerNumber(String trailerNumber) { this.trailerNumber = trailerNumber; }
    public String getSealNumber() { return sealNumber; }
    public void setSealNumber(String sealNumber) { this.sealNumber = sealNumber; }

    public interface Repository extends GovernedRepository<TransportLoad> {
        Optional<TransportLoad> findByTenantIdAndLoadNumber(String tenantId, String loadNumber);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @Query("select e.id from TransportLoad e where e.tenantId = :tenantId and e.loadNumber = :number")
        Optional<Long> idOf(@Param("tenantId") String tenantId, @Param("number") String number);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from TransportLoad e where e.id = :id")
        TransportLoad lockById(@Param("id") Long id);

        /** work: LATE = on the road after the day agreed with the carrier; PROBLEMS = open delivery problems; INVOICE = an invoice waits for a decision. */
        @Query("select e from TransportLoad e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:carrier is null or e.carrierRef = :carrier)"
                + " and (:q is null or lower(e.loadNumber) like :q or lower(e.carrierReference) like :q or exists (select s.id from TransportShipment s where s.loadId = e.id"
                + " and (lower(s.shipmentNumber) like :q or lower(s.orderNumber) like :q)))"
                + " and (:work is null"
                + " or :work = 'LATE' and e.status = com.rollingstone.scm.shipping.transport.TransportLoad.Status.IN_TRANSIT and (e.expectedDelivery > e.plannedDelivery or e.plannedDelivery < :today)"
                + " or :work = 'PROBLEMS' and exists (select d.id from TransportDiscrepancy d where d.loadId = e.id and d.status = com.rollingstone.scm.shipping.transport.TransportDiscrepancy.Status.OPEN)"
                + " or :work = 'INVOICE' and exists (select i.id from FreightInvoice i where i.loadId = e.id and i.status = com.rollingstone.scm.shipping.transport.FreightInvoice.Status.TO_DECIDE))")
        Page<TransportLoad> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("carrier") String carrier, @Param("q") String q,
                                   @Param("work") String work, @Param("today") LocalDate today, Pageable pageable);
    }
}
