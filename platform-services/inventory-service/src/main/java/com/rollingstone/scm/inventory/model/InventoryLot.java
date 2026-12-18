package com.rollingstone.scm.inventory.model;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * A production batch of an item from one owner (lot code as printed on the case), with its dates. Lot-controlled
 * items (item-service: lotControlled) can only be received with a lot; FEFO allocation uses {@code expiresOn}.
 */
@Entity
@Table(name = "inventory_lot")
public class InventoryLot extends GovernedEntity {

    @Column(name = "owner_id", nullable = false, updatable = false)
    private Long ownerId;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "lot_code", nullable = false, updatable = false, length = 64)
    private String lotCode;

    @Column(name = "manufactured_on")
    private LocalDate manufacturedOn;

    @Column(name = "expires_on")
    private LocalDate expiresOn;

    @Column(name = "origin_country", columnDefinition = "char(2)")
    private String originCountry;

    protected InventoryLot() {
    }

    public InventoryLot(String tenantId, Long ownerId, String itemRef, String lotCode) {
        super(tenantId);
        this.ownerId = ownerId;
        this.itemRef = itemRef;
        this.lotCode = lotCode;
    }

    public Long getOwnerId() { return ownerId; }
    public String getItemRef() { return itemRef; }
    public String getLotCode() { return lotCode; }
    public LocalDate getManufacturedOn() { return manufacturedOn; }
    public LocalDate getExpiresOn() { return expiresOn; }
    public String getOriginCountry() { return originCountry; }

    public void dates(LocalDate manufacturedOn, LocalDate expiresOn, String originCountry) {
        this.manufacturedOn = manufacturedOn;
        this.expiresOn = expiresOn;
        this.originCountry = originCountry;
    }

    public interface Repository extends GovernedRepository<InventoryLot> {
        Optional<InventoryLot> findByTenantIdAndOwnerIdAndItemRefAndLotCode(String tenantId, Long ownerId, String itemRef, String lotCode);
        List<InventoryLot> findByTenantIdAndItemRefAndLotCode(String tenantId, String itemRef, String lotCode);

        List<InventoryLot> findByTenantIdAndLotCode(String tenantId, String lotCode);
        long countByTenantIdAndOwnerIdAndLifecycleStatus(String tenantId, Long ownerId, GovernedEntity.Lifecycle status);

        @org.springframework.data.jpa.repository.Query("select e from InventoryLot e where e.tenantId = :tenantId"
                + " and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.lotCode) like :q or lower(e.itemRef) like :q)")
        org.springframework.data.domain.Page<InventoryLot> search(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status,
                @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    }
}
