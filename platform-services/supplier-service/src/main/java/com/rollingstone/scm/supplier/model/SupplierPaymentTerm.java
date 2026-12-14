package com.rollingstone.scm.supplier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** The payment terms agreed between a supplier and one of the tenant's legal entities, per currency. */
@Entity
@Table(name = "supplier_payment_term")
public class SupplierPaymentTerm extends GovernedEntity {

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "legal_entity_ref", nullable = false)
    private String legalEntityRef;

    @Column(name = "payment_term_ref", nullable = false)
    private String paymentTermRef;

    @Column(name = "currency_code", nullable = false, columnDefinition = "char(3)")
    private String currencyCode;

    protected SupplierPaymentTerm() {
    }

    public SupplierPaymentTerm(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, String legalEntityRef, String paymentTermRef, String currencyCode) {
        this.supplierId = supplierId;
        this.legalEntityRef = legalEntityRef;
        this.paymentTermRef = paymentTermRef;
        this.currencyCode = currencyCode;
    }

    public Long getSupplierId() { return supplierId; }
    public String getLegalEntityRef() { return legalEntityRef; }
    public String getPaymentTermRef() { return paymentTermRef; }
    public String getCurrencyCode() { return currencyCode; }

    public interface Repository extends GovernedRepository<SupplierPaymentTerm> {
        java.util.Optional<SupplierPaymentTerm> findByTenantIdAndSupplierIdAndLegalEntityRefAndCurrencyCode(String tenantId, Long supplierId, String le, String currency);
        java.util.List<SupplierPaymentTerm> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
    }
}
