package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.time.Instant;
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

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/**
 * Stock reserved for one demand line (an order line, a transfer, a work order) of an owner's item in a facility.
 * {@code allocationKey} is the demand's own key and makes the request idempotent across retries. Its details say from
 * which balances the quantity was reserved; picking consumes them, cancelling releases them.
 */
@Entity
@Table(name = "allocation")
public class Allocation extends GovernedEntity {

    public enum Status {
        /** Everything requested is reserved. */ ALLOCATED,
        /** Less than requested was available; the rest is short. */ PARTIALLY_ALLOCATED,
        /** Some of the reserved quantity has been issued. */ PARTIALLY_CONSUMED,
        /** Everything reserved was issued. */ CONSUMED,
        /** What was not issued was given back (cancelled). */ RELEASED,
        /** Released automatically at expiresAt. */ EXPIRED;

        public boolean open() {
            return this == ALLOCATED || this == PARTIALLY_ALLOCATED || this == PARTIALLY_CONSUMED;
        }
    }

    @Column(name = "facility_ref", nullable = false, updatable = false, length = 64)
    private String facilityRef;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private Long ownerId;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "demand_type", nullable = false, updatable = false, length = 64)
    private String demandType;

    @Column(name = "demand_ref", nullable = false, updatable = false, length = 64)
    private String demandRef;

    @Column(name = "demand_line_ref", nullable = false, updatable = false, length = 64)
    private String demandLineRef;

    @Column(name = "allocation_key", nullable = false, updatable = false, length = 64)
    private String allocationKey;

    @Column(name = "requested_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal requestedQty;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "expires_at")
    private Instant expiresAt;

    protected Allocation() {
    }

    public Allocation(String tenantId, String facilityRef, Long ownerId, String itemRef, String demandType, String demandRef,
                      String demandLineRef, String allocationKey, BigDecimal requestedQty, Instant expiresAt) {
        super(tenantId);
        this.facilityRef = facilityRef;
        this.ownerId = ownerId;
        this.itemRef = itemRef;
        this.demandType = demandType;
        this.demandRef = demandRef;
        this.demandLineRef = demandLineRef;
        this.allocationKey = allocationKey;
        this.requestedQty = requestedQty;
        this.expiresAt = expiresAt;
        this.status = Status.ALLOCATED;
    }

    public String getFacilityRef() { return facilityRef; }
    public Long getOwnerId() { return ownerId; }
    public String getItemRef() { return itemRef; }
    public String getDemandType() { return demandType; }
    public String getDemandRef() { return demandRef; }
    public String getDemandLineRef() { return demandLineRef; }
    public String getAllocationKey() { return allocationKey; }
    public BigDecimal getRequestedQty() { return requestedQty; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getExpiresAt() { return expiresAt; }

    public interface Repository extends GovernedRepository<Allocation> {
        Optional<Allocation> findByTenantIdAndAllocationKey(String tenantId, String allocationKey);

        @Query("select a from Allocation a where a.status in :open and a.expiresAt is not null and a.expiresAt < :now order by a.expiresAt")
        List<Allocation> expired(@Param("open") List<Status> open, @Param("now") Instant now, Pageable pageable);

        @Query("""
                select a from Allocation a where a.tenantId = :tenantId
                  and (:status is null or a.status = :status)
                  and (:facility is null or a.facilityRef = :facility)
                  and (:item is null or a.itemRef = :item)
                  and (:q is null or lower(a.allocationKey) like :q or lower(a.demandRef) like :q)
                order by a.id desc""")
        Page<Allocation> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("facility") String facility,
                                @Param("item") String item, @Param("q") String q, Pageable pageable);

        long countByTenantIdAndStatusIn(String tenantId, List<Status> statuses);
    }
}
