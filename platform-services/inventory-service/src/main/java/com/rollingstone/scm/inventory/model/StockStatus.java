package com.rollingstone.scm.inventory.model;

import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * The condition stock is in (AVAILABLE, QC_HOLD, DAMAGED, ...). {@code allocatable}: orders may reserve it;
 * {@code sellable}: it counts as sellable stock for availability (ATP). Every balance has exactly one status.
 */
@Entity
@Table(name = "stock_status")
public class StockStatus extends GovernedEntity {

    /** The status receipts get when none is given. */
    public static final String AVAILABLE = "AVAILABLE";

    @Column(name = "status_code", nullable = false, updatable = false, length = 64)
    private String statusCode;

    @Column(name = "description", nullable = false, length = 200)
    private String description;

    @Column(name = "allocatable", nullable = false, columnDefinition = "tinyint unsigned")
    private boolean allocatable;

    @Column(name = "sellable", nullable = false, columnDefinition = "tinyint unsigned")
    private boolean sellable;

    protected StockStatus() {
    }

    public StockStatus(String tenantId, String statusCode) {
        super(tenantId);
        this.statusCode = statusCode;
    }

    public String getStatusCode() { return statusCode; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public boolean isAllocatable() { return allocatable; }
    public void setAllocatable(boolean allocatable) { this.allocatable = allocatable; }
    public boolean isSellable() { return sellable; }
    public void setSellable(boolean sellable) { this.sellable = sellable; }

    public interface Repository extends GovernedRepository<StockStatus> {
        Optional<StockStatus> findByTenantIdAndStatusCode(String tenantId, String statusCode);
        boolean existsByTenantIdAndStatusCode(String tenantId, String statusCode);

        @org.springframework.data.jpa.repository.Query("select e from StockStatus e where e.tenantId = :tenantId"
                + " and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.statusCode) like :q or lower(e.description) like :q)")
        org.springframework.data.domain.Page<StockStatus> search(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status,
                @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    }
}
