package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;

/** A commercial relationship with a customer: who sells (legal entity), on which terms, with how much credit. */
@Entity
@Table(name = "customer_account")
public class CustomerAccount extends GovernedEntity {

    public enum CreditStatus { NOT_APPLICABLE, APPROVED, HOLD, REVIEW }

    /** RETAIL, WHOLESALE, MARKETPLACE or 3PL ("3PL" is not a Java name, hence THIRD_PARTY_LOGISTICS and a converter). */
    public enum AccountType {
        RETAIL("RETAIL"), WHOLESALE("WHOLESALE"), MARKETPLACE("MARKETPLACE"), THIRD_PARTY_LOGISTICS("3PL");

        private final String db;

        AccountType(String db) { this.db = db; }

        public String db() { return db; }

        public static AccountType of(String value) {
            for (AccountType t : values()) {
                if (t.db.equalsIgnoreCase(value) || t.name().equalsIgnoreCase(value)) {
                    return t;
                }
            }
            return null;
        }

        @jakarta.persistence.Converter
        public static class Converter implements jakarta.persistence.AttributeConverter<AccountType, String> {
            @Override public String convertToDatabaseColumn(AccountType t) { return t == null ? null : t.db; }
            @Override public AccountType convertToEntityAttribute(String s) { return s == null ? null : of(s); }
        }
    }

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "account_number", nullable = false)
    private String accountNumber;

    @Column(name = "organization_ref", nullable = false)
    private String organizationRef;

    @Convert(converter = AccountType.Converter.class)
    @Column(name = "account_type", nullable = false, columnDefinition = "enum('RETAIL','WHOLESALE','MARKETPLACE','3PL')")
    private AccountType accountType;

    @Enumerated(EnumType.STRING)
    @Column(name = "credit_status", nullable = false)
    private CreditStatus creditStatus;

    @Column(name = "credit_limit", precision = 20, scale = 6)
    private BigDecimal creditLimit;

    @Column(name = "currency_code", nullable = false, columnDefinition = "char(3)")
    private String currencyCode;

    @Column(name = "payment_term_ref")
    private String paymentTermRef;

    protected CustomerAccount() {
    }

    public CustomerAccount(String tenantId) {
        super(tenantId);
    }

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getAccountNumber() { return accountNumber; }
    public void setAccountNumber(String accountNumber) { this.accountNumber = accountNumber; }
    public String getOrganizationRef() { return organizationRef; }
    public void setOrganizationRef(String organizationRef) { this.organizationRef = organizationRef; }
    public AccountType getAccountType() { return accountType; }
    public void setAccountType(AccountType accountType) { this.accountType = accountType; }
    public CreditStatus getCreditStatus() { return creditStatus; }
    public void setCreditStatus(CreditStatus creditStatus) { this.creditStatus = creditStatus; }
    public BigDecimal getCreditLimit() { return creditLimit; }
    public void setCreditLimit(BigDecimal creditLimit) { this.creditLimit = creditLimit; }
    public String getCurrencyCode() { return currencyCode; }
    public void setCurrencyCode(String currencyCode) { this.currencyCode = currencyCode; }
    public String getPaymentTermRef() { return paymentTermRef; }
    public void setPaymentTermRef(String paymentTermRef) { this.paymentTermRef = paymentTermRef; }

    public interface Repository extends GovernedRepository<CustomerAccount> {
        java.util.Optional<CustomerAccount> findByTenantIdAndAccountNumber(String tenantId, String accountNumber);
        java.util.List<CustomerAccount> findByTenantIdAndCustomerId(String tenantId, Long customerId);
    }
}
