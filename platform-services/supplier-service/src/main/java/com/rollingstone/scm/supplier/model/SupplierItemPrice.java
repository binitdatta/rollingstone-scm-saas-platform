package com.rollingstone.scm.supplier.model;

import java.math.BigDecimal;
import java.time.Instant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A contract price of a supplier item: from a minimum quantity (price break), in the contract's currency, for a validity window. */
@Entity
@Table(name = "supplier_item_price")
public class SupplierItemPrice extends GovernedEntity {

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "supplier_item_id", nullable = false)
    private Long supplierItemId;

    @Column(name = "contract_id", nullable = false)
    private Long contractId;

    @Column(name = "currency_code", nullable = false, columnDefinition = "char(3)")
    private String currencyCode;

    @Column(name = "minimum_quantity", nullable = false, precision = 20, scale = 6)
    private BigDecimal minimumQuantity;

    @Column(name = "unit_price", nullable = false, precision = 20, scale = 6)
    private BigDecimal unitPrice;

    @Column(name = "valid_from", nullable = false)
    private Instant validFrom;

    @Column(name = "valid_to")
    private Instant validTo;

    protected SupplierItemPrice() {
    }

    public SupplierItemPrice(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, Long supplierItemId, Long contractId, String currencyCode, BigDecimal minimumQuantity, BigDecimal unitPrice, Instant validFrom, Instant validTo) {
        this.supplierId = supplierId;
        this.supplierItemId = supplierItemId;
        this.contractId = contractId;
        this.currencyCode = currencyCode;
        this.minimumQuantity = minimumQuantity;
        this.unitPrice = unitPrice;
        this.validFrom = validFrom;
        this.validTo = validTo;
    }

    public Long getSupplierId() { return supplierId; }
    public Long getSupplierItemId() { return supplierItemId; }
    public Long getContractId() { return contractId; }
    public String getCurrencyCode() { return currencyCode; }
    public BigDecimal getMinimumQuantity() { return minimumQuantity; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public Instant getValidFrom() { return validFrom; }
    public Instant getValidTo() { return validTo; }

    public interface Repository extends GovernedRepository<SupplierItemPrice> {
        java.util.List<SupplierItemPrice> findByTenantIdAndSupplierItemId(String tenantId, Long supplierItemId);
        long countByTenantIdAndSupplierItemIdAndLifecycleStatus(String tenantId, Long supplierItemId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndContractIdAndLifecycleStatus(String tenantId, Long contractId, GovernedEntity.Lifecycle status);
    }
}
