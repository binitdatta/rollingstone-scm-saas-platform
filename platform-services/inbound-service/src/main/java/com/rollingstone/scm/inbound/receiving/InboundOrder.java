package com.rollingstone.scm.inbound.receiving;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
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
 * What a facility expects to receive: built from an ASN or from a purchase order's open deliveries. source_ref is the
 * ASN or purchase order id, source_number its number.
 */
@Entity
@Table(name = "inbound_order")
public class InboundOrder extends GovernedEntity {

    public enum SourceType { ASN, PURCHASE_ORDER }

    public enum Status { OPEN, RECEIVING, RECEIVED, CLOSED, CANCELLED }

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "inbound_number", nullable = false, updatable = false, length = 64)
    private String inboundNumber;

    @Column(name = "order_type_id", nullable = false, updatable = false)
    private Long orderTypeId;

    @Column(name = "source_number", nullable = false, updatable = false, length = 64)
    private String sourceNumber;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "source_type", nullable = false, updatable = false, length = 64)
    private SourceType sourceType;

    @Column(name = "source_ref", nullable = false, updatable = false)
    private Long sourceRef;

    @Column(name = "supplier_ref", length = 64)
    private String supplierRef;

    @Column(name = "asn_ref")
    private Long asnRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "expected_at")
    private Instant expectedAt;

    protected InboundOrder() {
    }

    public InboundOrder(String tenantId, String facilityRef, String inboundNumber, Long orderTypeId, String sourceNumber, SourceType sourceType, Long sourceRef) {
        super(tenantId);
        this.facilityRef = facilityRef;
        this.inboundNumber = inboundNumber;
        this.orderTypeId = orderTypeId;
        this.sourceNumber = sourceNumber;
        this.sourceType = sourceType;
        this.sourceRef = sourceRef;
    }

    public String getFacilityRef() { return facilityRef; }
    public String getInboundNumber() { return inboundNumber; }
    public Long getOrderTypeId() { return orderTypeId; }
    public String getSourceNumber() { return sourceNumber; }
    public SourceType getSourceType() { return sourceType; }
    public Long getSourceRef() { return sourceRef; }
    public String getSupplierRef() { return supplierRef; }
    public void setSupplierRef(String supplierRef) { this.supplierRef = supplierRef; }
    public Long getAsnRef() { return asnRef; }
    public void setAsnRef(Long asnRef) { this.asnRef = asnRef; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getExpectedAt() { return expectedAt; }
    public void setExpectedAt(Instant expectedAt) { this.expectedAt = expectedAt; }

    public interface Repository extends GovernedRepository<InboundOrder> {
        Optional<InboundOrder> findByTenantIdAndInboundNumber(String tenantId, String inboundNumber);

        boolean existsByTenantIdAndInboundNumber(String tenantId, String inboundNumber);

        boolean existsByTenantIdAndSourceTypeAndSourceRefAndStatusNot(String tenantId, SourceType sourceType, Long sourceRef, Status status);

        boolean existsByTenantIdAndSourceTypeAndSourceRefAndStatusIn(String tenantId, SourceType sourceType, Long sourceRef, Collection<Status> statuses);

        List<InboundOrder> findByTenantIdAndSourceTypeAndSourceRefOrderById(String tenantId, SourceType sourceType, Long sourceRef);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndOrderTypeIdAndStatusIn(String tenantId, Long orderTypeId, Collection<Status> statuses);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from InboundOrder e where e.id = :id")
        InboundOrder lockById(@Param("id") Long id);
        @Query("select e from InboundOrder e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:facility is null or e.facilityRef = :facility) and (:q is null or lower(e.inboundNumber) like :q or lower(e.sourceNumber) like :q)")
        Page<InboundOrder> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("facility") String facility, @Param("q") String q, Pageable pageable);
    }
}
