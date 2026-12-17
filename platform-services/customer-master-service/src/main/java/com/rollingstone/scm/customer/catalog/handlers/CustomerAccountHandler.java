package com.rollingstone.scm.customer.catalog.handlers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.AccountAddress;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerAccount;
import com.rollingstone.scm.customer.model.CustomerAccount.AccountType;
import com.rollingstone.scm.customer.model.CustomerAccount.CreditStatus;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.customer.remote.OwnerServices;
import com.rollingstone.scm.customer.remote.OwnerServices.Ref;

/**
 * An account: the commercial relationship between one of the tenant's legal entities (sellingEntityCode, owned by
 * enterprise-service) and a customer. RETAIL and MARKETPLACE accounts pay up front, so credit does not apply;
 * WHOLESALE and 3PL accounts buy on terms: they need a payment term and start in credit REVIEW until a credit review
 * is approved. Credit status and limit are never typed in: only an approved credit review sets them.
 */
@Component
public class CustomerAccountHandler extends DetailHandler<CustomerAccount, Requests.CustomerAccountRequest> {

    public static final Set<AccountType> PREPAID = Set.of(AccountType.RETAIL, AccountType.MARKETPLACE);

    private final CustomerAccount.Repository repository;
    private final AccountAddress.Repository accountAddresses;
    private final CustomerRefs refs;
    private final OwnerServices owners;

    public CustomerAccountHandler(Lookups lookups, CustomerAccount.Repository repository, AccountAddress.Repository accountAddresses,
                                  CustomerRefs refs, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.accountAddresses = accountAddresses;
        this.refs = refs;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.CUSTOMER_ACCOUNT; }
    @Override public Class<Requests.CustomerAccountRequest> requestType() { return Requests.CustomerAccountRequest.class; }
    @Override public CustomerAccount.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("customerCode", "Customer", MasterType.CUSTOMER, null).fixed(),
                FieldSpec.text("accountNumber", "Account number", true, "Unique in the tenant, e.g. 100045 or MW-0001").fixed(),
                FieldSpec.text("sellingEntityCode", "Selling legal entity", true, "Our company that sells and invoices, e.g. ACME-US").locked(),
                FieldSpec.options("accountType", "Account type", List.of("RETAIL", "WHOLESALE", "MARKETPLACE", "3PL"),
                        "RETAIL / MARKETPLACE pay up front; WHOLESALE / 3PL buy on credit").fixed(),
                FieldSpec.text("currencyCode", "Currency", true, "ISO 4217").locked(),
                FieldSpec.text("paymentTermCode", "Payment term", false, "Required for WHOLESALE and 3PL, e.g. NET30"));
    }

    @Override
    public CustomerAccount create(String tenantId, Requests.CustomerAccountRequest r) {
        CustomerAccount a = new CustomerAccount(tenantId);
        String number = r.accountNumber().trim();
        repository.findByTenantIdAndAccountNumber(tenantId, number).ifPresent(o -> {
            throw new ApiException.Conflict("ACCOUNT_NUMBER_EXISTS", "Account number " + number + " is already used (customer "
                    + refs.customerCode(o.getCustomerId()) + ")");
        });
        a.setAccountNumber(number);
        fill(a, r);
        a.setCreditStatus(PREPAID.contains(a.getAccountType()) ? CreditStatus.NOT_APPLICABLE : CreditStatus.REVIEW);
        return a;
    }

    @Override
    public void apply(CustomerAccount a, Requests.CustomerAccountRequest r) {
        fill(a, r);
    }

    private void fill(CustomerAccount a, Requests.CustomerAccountRequest r) {
        Customer c = refs.customer(a.getTenantId(), r.customerCode());
        AccountType type = AccountType.of(r.accountType());
        if (type == null) {
            throw new ApiException.BusinessRule("UNKNOWN_ACCOUNT_TYPE", "accountType must be one of RETAIL, WHOLESALE, MARKETPLACE, 3PL (got '"
                    + r.accountType() + "')");
        }
        String term = Rules.upper(r.paymentTermCode());
        if (!PREPAID.contains(type) && term == null) {
            throw new ApiException.BusinessRule("PAYMENT_TERM_REQUIRED", "A " + type.db() + " account buys on credit and needs a payment term (e.g. NET30)");
        }
        List<Ref> check = new ArrayList<>();
        if (!r.sellingEntityCode().equals(a.getOrganizationRef())) {
            check.add(Ref.legalEntity(r.sellingEntityCode(), "sellingEntityCode"));
        }
        if (!r.currencyCode().equals(a.getCurrencyCode())) {
            check.add(Ref.currency(r.currencyCode(), "currencyCode"));
        }
        if (term != null && !term.equals(a.getPaymentTermRef())) {
            check.add(Ref.paymentTerm(term, "paymentTermCode"));
        }
        owners.requireActive(a.getTenantId(), check);
        a.setCustomerId(c.getId());
        a.setOrganizationRef(r.sellingEntityCode());
        a.setAccountType(type);
        a.setCurrencyCode(r.currencyCode());
        a.setPaymentTermRef(term);
    }

    @Override
    protected void describe(CustomerAccount a, Map<String, Object> v) {
        v.put("customerCode", refs.customerCode(a.getCustomerId()));
        v.put("accountNumber", a.getAccountNumber());
        v.put("sellingEntityCode", a.getOrganizationRef());
        v.put("accountType", a.getAccountType() == null ? null : a.getAccountType().db());
        v.put("currencyCode", a.getCurrencyCode());
        v.put("paymentTermCode", a.getPaymentTermRef());
        v.put("creditStatus", a.getCreditStatus() == null ? null : a.getCreditStatus().name());
        v.put("creditLimit", Rules.num(a.getCreditLimit()));
    }

    @Override
    public List<GovernedEntity> parents(CustomerAccount a) {
        return List.of(refs.customerById(a.getCustomerId()));
    }

    @Override
    public long activeDependents(CustomerAccount a) {
        return accountAddresses.findByTenantIdAndAccountId(a.getTenantId(), a.getId()).stream()
                .filter(x -> x.getLifecycleStatus() == Lifecycle.ACTIVE).count();
    }

    @Override
    public String summary(CustomerAccount a) {
        return a.getAccountNumber() + " (" + refs.customerCode(a.getCustomerId()) + ", " + a.getAccountType().db() + ")";
    }
}
