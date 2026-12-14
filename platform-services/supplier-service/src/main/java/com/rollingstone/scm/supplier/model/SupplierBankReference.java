package com.rollingstone.scm.supplier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** Where a supplier is paid: a token at the payment provider and the masked account. The full account number is never stored here. */
@Entity
@Table(name = "supplier_bank_reference")
public class SupplierBankReference extends GovernedEntity {

    public enum Verification { PENDING, VERIFIED, REJECTED }

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "payment_provider_ref", nullable = false)
    private String paymentProviderRef;

    @Column(name = "masked_account", nullable = false)
    private String maskedAccount;

    @Column(name = "currency_code", nullable = false, columnDefinition = "char(3)")
    private String currencyCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_status", nullable = false)
    private Verification verificationStatus;

    protected SupplierBankReference() {
    }

    public SupplierBankReference(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, String paymentProviderRef, String maskedAccount, String currencyCode) {
        this.supplierId = supplierId;
        this.paymentProviderRef = paymentProviderRef;
        this.maskedAccount = maskedAccount;
        this.currencyCode = currencyCode;
    }

    public void verify(Verification status) {
        this.verificationStatus = status;
    }

    public Long getSupplierId() { return supplierId; }
    public String getPaymentProviderRef() { return paymentProviderRef; }
    public String getMaskedAccount() { return maskedAccount; }
    public String getCurrencyCode() { return currencyCode; }
    public Verification getVerificationStatus() { return verificationStatus; }

    public interface Repository extends GovernedRepository<SupplierBankReference> {
        java.util.Optional<SupplierBankReference> findByTenantIdAndSupplierIdAndPaymentProviderRef(String tenantId, Long supplierId, String ref);
        java.util.List<SupplierBankReference> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
    }
}
