package com.rollingstone.scm.inventory.model;

import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * Who legally owns stock in a facility: an enterprise legal entity (its code in {@code owner_ref}), known here under
 * {@code owner_code}. A 3PL keeps several owners in one building; every balance, lot and handling unit has exactly one.
 * {@code status} OPEN accepts receipts; BLOCKED keeps the stock but refuses new receipts (e.g. a client in dispute).
 */
@Entity
@Table(name = "inventory_owner")
public class InventoryOwner extends GovernedEntity {

    public static final String OPEN = "OPEN";
    public static final String BLOCKED = "BLOCKED";

    @Column(name = "owner_ref", nullable = false, length = 64)
    private String ownerRef;

    @Column(name = "owner_code", nullable = false, updatable = false, length = 64)
    private String ownerCode;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    protected InventoryOwner() {
    }

    public InventoryOwner(String tenantId, String ownerCode) {
        super(tenantId);
        this.ownerCode = ownerCode;
    }

    public String getOwnerRef() { return ownerRef; }
    public void setOwnerRef(String ownerRef) { this.ownerRef = ownerRef; }
    public String getOwnerCode() { return ownerCode; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public interface Repository extends GovernedRepository<InventoryOwner> {
        Optional<InventoryOwner> findByTenantIdAndOwnerCode(String tenantId, String ownerCode);
        Optional<InventoryOwner> findByTenantIdAndOwnerRef(String tenantId, String ownerRef);
        boolean existsByTenantIdAndOwnerCode(String tenantId, String ownerCode);

        @org.springframework.data.jpa.repository.Query("select e from InventoryOwner e where e.tenantId = :tenantId"
                + " and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.ownerCode) like :q or lower(e.ownerRef) like :q)")
        org.springframework.data.domain.Page<InventoryOwner> search(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status,
                @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    }
}
