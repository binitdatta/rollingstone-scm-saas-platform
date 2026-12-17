package com.rollingstone.scm.customer.catalog.handlers;

import java.util.Locale;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerAccount;
import com.rollingstone.scm.customer.model.CustomerAddress;
import com.rollingstone.scm.customer.model.CustomerGroup;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;

/**
 * Resolves the business keys requests use into records: a customer by code, an account by its account number
 * (unique in the tenant), an address by the customer's own address code. Addresses are looked up within one customer
 * only, so address codes (HQ, DC-1) may repeat across customers.
 */
@Component
public class CustomerRefs {

    private final Customer.Repository customers;
    private final CustomerGroup.Repository groups;
    private final CustomerAccount.Repository accounts;
    private final CustomerAddress.Repository addresses;

    public CustomerRefs(Customer.Repository customers, CustomerGroup.Repository groups, CustomerAccount.Repository accounts,
                        CustomerAddress.Repository addresses) {
        this.customers = customers;
        this.groups = groups;
        this.accounts = accounts;
        this.addresses = addresses;
    }

    public Customer customer(String tenantId, String code, String field) {
        String c = code.trim().toUpperCase(Locale.ROOT);
        Customer customer = customers.findByTenantIdAndCode(tenantId, c)
                .orElseThrow(() -> unknown(field, "customer '" + c + "' does not exist"));
        return usable(customer, field, "customer " + c);
    }

    public Customer customer(String tenantId, String code) {
        return customer(tenantId, code, "customerCode");
    }

    public CustomerGroup groupOrNull(String tenantId, String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String c = code.trim().toUpperCase(Locale.ROOT);
        CustomerGroup g = groups.findByTenantIdAndCode(tenantId, c)
                .orElseThrow(() -> unknown("groupCode", "customer group '" + c + "' does not exist"));
        return usable(g, "groupCode", "customer group " + c);
    }

    public CustomerAccount account(String tenantId, String accountNumber) {
        String n = accountNumber.trim();
        CustomerAccount a = accounts.findByTenantIdAndAccountNumber(tenantId, n)
                .orElseThrow(() -> unknown("accountNumber", "account '" + n + "' does not exist"));
        return usable(a, "accountNumber", "account " + n);
    }

    public CustomerAddress address(Customer c, String addressCode) {
        String code = addressCode.trim().toUpperCase(Locale.ROOT);
        CustomerAddress a = addresses.findByTenantIdAndCustomerIdAndAddressCode(c.getTenantId(), c.getId(), code)
                .orElseThrow(() -> unknown("addressCode", "customer " + c.getCode() + " has no address '" + code + "'"));
        return usable(a, "addressCode", "address " + c.getCode() + "/" + code);
    }

    public Customer customerById(Long id) {
        return customers.findById(id).orElseThrow();
    }

    public CustomerGroup groupById(Long id) {
        return groups.findById(id).orElseThrow();
    }

    public CustomerAccount accountById(Long id) {
        return accounts.findById(id).orElseThrow();
    }

    public CustomerAddress addressById(Long id) {
        return addresses.findById(id).orElseThrow();
    }

    public String customerCode(Long id) {
        return id == null ? null : customers.findById(id).map(Customer::getCode).orElse("#" + id);
    }

    public String groupCode(Long id) {
        return id == null ? null : groups.findById(id).map(CustomerGroup::getCode).orElse("#" + id);
    }

    public String accountNumber(Long id) {
        return id == null ? null : accounts.findById(id).map(CustomerAccount::getAccountNumber).orElse("#" + id);
    }

    public String addressCode(Long id) {
        return id == null ? null : addresses.findById(id).map(CustomerAddress::getAddressCode).orElse("#" + id);
    }

    private static <T extends GovernedEntity> T usable(T e, String field, String what) {
        if (e.getLifecycleStatus() == Lifecycle.ARCHIVED) {
            throw new ApiException.BusinessRule("REFERENCE_ARCHIVED", field + ": " + what + " is archived");
        }
        return e;
    }

    static ApiException unknown(String field, String why) {
        return new ApiException.BusinessRule("UNKNOWN_REFERENCE", field + ": " + why);
    }
}
