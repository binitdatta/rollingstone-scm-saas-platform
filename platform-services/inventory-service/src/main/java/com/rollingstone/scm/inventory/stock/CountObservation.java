package com.rollingstone.scm.inventory.stock;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/**
 * What a counter found at the task's location for one owner/item (lot, status): the quantity, in which round. The
 * balance it is compared with is null when the system knew nothing of this stock there (found stock).
 */
@Entity
@Table(name = "count_observation")
public class CountObservation extends GovernedEntity {

    @Column(name = "count_task_id", nullable = false, updatable = false)
    private Long countTaskId;

    @Column(name = "balance_id", updatable = false)
    private Long balanceId;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private Long ownerId;

    @Column(name = "count_round", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer countRound;

    @Column(name = "observed_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal observedQty;

    @Column(name = "counted_by", nullable = false, updatable = false, length = 200)
    private String countedBy;

    @Column(name = "counted_at", nullable = false, updatable = false)
    private Instant countedAt;

    protected CountObservation() {
    }

    public CountObservation(String tenantId, Long countTaskId, Long balanceId, String itemRef, Long ownerId, int countRound,
                            BigDecimal observedQty, String countedBy, Instant countedAt) {
        super(tenantId);
        this.countTaskId = countTaskId;
        this.balanceId = balanceId;
        this.itemRef = itemRef;
        this.ownerId = ownerId;
        this.countRound = countRound;
        this.observedQty = observedQty;
        this.countedBy = countedBy;
        this.countedAt = countedAt;
    }

    public Long getCountTaskId() { return countTaskId; }
    public Long getBalanceId() { return balanceId; }
    public String getItemRef() { return itemRef; }
    public Long getOwnerId() { return ownerId; }
    public Integer getCountRound() { return countRound; }
    public BigDecimal getObservedQty() { return observedQty; }
    public String getCountedBy() { return countedBy; }
    public Instant getCountedAt() { return countedAt; }

    public interface Repository extends GovernedRepository<CountObservation> {
        List<CountObservation> findByTenantIdAndCountTaskIdOrderById(String tenantId, Long countTaskId);
    }
}
