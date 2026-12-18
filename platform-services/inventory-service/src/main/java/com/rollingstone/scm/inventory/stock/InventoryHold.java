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
 * A block on part of a balance (quality check, damage, recall, customs, legal): held stock stays on hand but cannot
 * be allocated or moved. Released in one or more steps ({@link HoldRelease}); quality and recall holds need a second
 * person to release them.
 */
@Entity
@Table(name = "inventory_hold")
public class InventoryHold extends GovernedEntity {

    public enum Status { ACTIVE, PARTIALLY_RELEASED, RELEASED }

    public static final List<String> TYPES = List.of("QUALITY", "DAMAGE", "RECALL", "CUSTOMS", "LEGAL", "INVESTIGATION");

    @Column(name = "balance_id", nullable = false, updatable = false)
    private Long balanceId;

    @Column(name = "hold_number", nullable = false, updatable = false, length = 64)
    private String holdNumber;

    @Column(name = "hold_type", nullable = false, updatable = false, length = 64)
    private String holdType;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "released_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal releasedQty;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "expires_at")
    private Instant expiresAt;

    protected InventoryHold() {
    }

    public InventoryHold(String tenantId, Long balanceId, String holdNumber, String holdType, String reasonCode, BigDecimal quantity,
                         Instant expiresAt) {
        super(tenantId);
        this.balanceId = balanceId;
        this.holdNumber = holdNumber;
        this.holdType = holdType;
        this.reasonCode = reasonCode;
        this.quantity = quantity;
        this.releasedQty = BigDecimal.ZERO;
        this.status = Status.ACTIVE;
        this.expiresAt = expiresAt;
    }

    public Long getBalanceId() { return balanceId; }
    public String getHoldNumber() { return holdNumber; }
    public String getHoldType() { return holdType; }
    public String getReasonCode() { return reasonCode; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getReleasedQty() { return releasedQty; }
    public Status getStatus() { return status; }
    public Instant getExpiresAt() { return expiresAt; }

    public BigDecimal remaining() {
        return quantity.subtract(releasedQty);
    }

    public void release(BigDecimal qty) {
        this.releasedQty = releasedQty.add(qty);
        this.status = remaining().signum() == 0 ? Status.RELEASED : Status.PARTIALLY_RELEASED;
    }

    /** Quality and recall holds are released by a second person (not the one who placed the hold). */
    public boolean needsSecondPerson() {
        return "QUALITY".equals(holdType) || "RECALL".equals(holdType);
    }

    public interface Repository extends GovernedRepository<InventoryHold> {
        Optional<InventoryHold> findByTenantIdAndHoldNumber(String tenantId, String holdNumber);

        List<InventoryHold> findByTenantIdAndBalanceIdAndStatusIn(String tenantId, Long balanceId, List<Status> statuses);

        @Query("""
                select h from InventoryHold h where h.tenantId = :tenantId
                  and (:status is null or h.status = :status)
                  and (:type is null or h.holdType = :type)
                  and (:q is null or lower(h.holdNumber) like :q or lower(h.reasonCode) like :q)
                order by h.id desc""")
        Page<InventoryHold> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("type") String type,
                                   @Param("q") String q, Pageable pageable);

        long countByTenantIdAndStatusIn(String tenantId, List<Status> statuses);

        /** Holds whose expiresAt has passed, every tenant (the expiry job releases them, each in its own tenant). */
        @Query("select h from InventoryHold h where h.status in :open and h.expiresAt is not null and h.expiresAt < :now order by h.expiresAt")
        List<InventoryHold> expired(@Param("open") List<Status> open, @Param("now") java.time.Instant now, org.springframework.data.domain.Pageable pageable);
    }
}
