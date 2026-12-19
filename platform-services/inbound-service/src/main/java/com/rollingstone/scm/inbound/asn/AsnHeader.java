package com.rollingstone.scm.inbound.asn;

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

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * An advance shipping notice: what a supplier says it has shipped to one facility, against which purchase orders.
 * Lives in scm_asn_db. Receipts never change it; they add rows to asn_receipt_projection.
 */
@Entity
@Table(name = "asn_header", catalog = "scm_asn_db")
public class AsnHeader extends GovernedEntity {

    public enum Status { ANNOUNCED, ARRIVED, RECEIVING, RECEIVED, CLOSED, CANCELLED }

    @Column(name = "asn_number", nullable = false, updatable = false, length = 64)
    private String asnNumber;

    @Column(name = "supplier_ref", nullable = false, length = 64)
    private String supplierRef;

    @Column(name = "supplier_site_ref", nullable = false, length = 64)
    private String supplierSiteRef;

    @Column(name = "destination_facility_ref", nullable = false, length = 64)
    private String destinationFacilityRef;

    @Column(name = "carrier_ref", length = 64)
    private String carrierRef;

    @Column(name = "shipment_reference", nullable = false, length = 64)
    private String shipmentReference;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "revision", nullable = false)
    private Integer revision;

    @Column(name = "shipped_at")
    private Instant shippedAt;

    @Column(name = "expected_arrival")
    private Instant expectedArrival;

    @Column(name = "transport_mode", nullable = false, length = 64)
    private String transportMode;

    protected AsnHeader() {
    }

    public AsnHeader(String tenantId, String asnNumber) {
        super(tenantId);
        this.asnNumber = asnNumber;
    }

    public String getAsnNumber() { return asnNumber; }
    public String getSupplierRef() { return supplierRef; }
    public void setSupplierRef(String supplierRef) { this.supplierRef = supplierRef; }
    public String getSupplierSiteRef() { return supplierSiteRef; }
    public void setSupplierSiteRef(String supplierSiteRef) { this.supplierSiteRef = supplierSiteRef; }
    public String getDestinationFacilityRef() { return destinationFacilityRef; }
    public void setDestinationFacilityRef(String destinationFacilityRef) { this.destinationFacilityRef = destinationFacilityRef; }
    public String getCarrierRef() { return carrierRef; }
    public void setCarrierRef(String carrierRef) { this.carrierRef = carrierRef; }
    public String getShipmentReference() { return shipmentReference; }
    public void setShipmentReference(String shipmentReference) { this.shipmentReference = shipmentReference; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Integer getRevision() { return revision; }
    public void setRevision(Integer revision) { this.revision = revision; }
    public Instant getShippedAt() { return shippedAt; }
    public void setShippedAt(Instant shippedAt) { this.shippedAt = shippedAt; }
    public Instant getExpectedArrival() { return expectedArrival; }
    public void setExpectedArrival(Instant expectedArrival) { this.expectedArrival = expectedArrival; }
    public String getTransportMode() { return transportMode; }
    public void setTransportMode(String transportMode) { this.transportMode = transportMode; }

    public interface Repository extends GovernedRepository<AsnHeader> {
        Optional<AsnHeader> findByTenantIdAndAsnNumber(String tenantId, String asnNumber);

        boolean existsByTenantIdAndAsnNumber(String tenantId, String asnNumber);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from AsnHeader e where e.id = :id")
        AsnHeader lockById(@Param("id") Long id);
        @Query("select e from AsnHeader e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:supplier is null or e.supplierRef = :supplier) and (:facility is null or e.destinationFacilityRef = :facility) and (:q is null or lower(e.asnNumber) like :q or lower(e.shipmentReference) like :q)")
        Page<AsnHeader> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("supplier") String supplier, @Param("facility") String facility, @Param("q") String q, Pageable pageable);
    }
}
