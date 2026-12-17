package com.rollingstone.scm.customer.catalog.handlers;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.AccountAddress;
import com.rollingstone.scm.customer.model.AccountAddress.AddressRole;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerAccount;
import com.rollingstone.scm.customer.model.CustomerAddress;
import com.rollingstone.scm.customer.model.GovernedEntity;

/**
 * What an address is for on an account: SHIP_TO, BILL_TO, SOLD_TO or RETURN_TO. The address must be one of the
 * account's customer's addresses; it can only become ACTIVE once the address is validated (ACTIVE). Each role has at
 * most one default per account, the one order capture picks when the order names none.
 */
@Component
public class AccountAddressHandler extends DetailHandler<AccountAddress, Requests.AccountAddressRequest> {

    private final AccountAddress.Repository repository;
    private final CustomerRefs refs;

    public AccountAddressHandler(Lookups lookups, AccountAddress.Repository repository, CustomerRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.ACCOUNT_ADDRESS; }
    @Override public Class<Requests.AccountAddressRequest> requestType() { return Requests.AccountAddressRequest.class; }
    @Override public AccountAddress.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("accountNumber", "Account number", true, null).fixed(),
                FieldSpec.text("addressCode", "Address code", true, "One of the account's customer's addresses").fixed(),
                FieldSpec.options("addressRole", "Role", List.of("SHIP_TO", "BILL_TO", "SOLD_TO", "RETURN_TO"), null).fixed(),
                FieldSpec.bool("isDefault", "Default for this role", "At most one default per role and account"));
    }

    @Override
    public AccountAddress create(String tenantId, Requests.AccountAddressRequest r) {
        AccountAddress x = new AccountAddress(tenantId);
        CustomerAccount account = refs.account(tenantId, r.accountNumber());
        Customer customer = refs.customerById(account.getCustomerId());
        CustomerAddress address = refs.address(customer, r.addressCode());
        AddressRole role = Rules.oneOf(r.addressRole(), AddressRole.class, "addressRole");
        repository.findByTenantIdAndAccountId(tenantId, account.getId()).stream()
                .filter(o -> o.getAddressId().equals(address.getId()) && o.getAddressRole() == role).findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("ACCOUNT_ADDRESS_EXISTS", address.getAddressCode() + " is already the " + role
                            + " of account " + account.getAccountNumber() + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
                });
        x.setCustomerId(customer.getId());
        x.setAccountId(account.getId());
        x.setAddressId(address.getId());
        x.setAddressRole(role);
        fill(x, r);
        return x;
    }

    @Override
    public void apply(AccountAddress x, Requests.AccountAddressRequest r) {
        fill(x, r);
    }

    private void fill(AccountAddress x, Requests.AccountAddressRequest r) {
        boolean dflt = Boolean.TRUE.equals(r.isDefault());
        if (dflt) {
            repository.findByTenantIdAndAccountId(x.getTenantId(), x.getAccountId()).stream()
                    .filter(o -> !o.getId().equals(x.getId()) && o.getAddressRole() == x.getAddressRole() && Boolean.TRUE.equals(o.isDefault())
                            && Rules.PENDING_OR_ACTIVE.contains(o.getLifecycleStatus()))
                    .findFirst().ifPresent(o -> {
                        throw new ApiException.Conflict("DEFAULT_ADDRESS_EXISTS", "Account " + refs.accountNumber(x.getAccountId())
                                + " already has a default " + x.getAddressRole() + ": " + refs.addressCode(o.getAddressId())
                                + " (#" + o.getId() + "). Clear that one first.");
                    });
        }
        x.setIsDefault(dflt);
    }

    @Override
    protected void describe(AccountAddress x, Map<String, Object> v) {
        v.put("accountNumber", refs.accountNumber(x.getAccountId()));
        v.put("customerCode", refs.customerCode(x.getCustomerId()));
        v.put("addressCode", refs.addressCode(x.getAddressId()));
        v.put("addressRole", x.getAddressRole().name());
        v.put("isDefault", x.isDefault());
    }

    @Override
    public List<GovernedEntity> parents(AccountAddress x) {
        return List.of(refs.accountById(x.getAccountId()), refs.addressById(x.getAddressId()));
    }

    @Override
    public String summary(AccountAddress x) {
        return refs.accountNumber(x.getAccountId()) + " " + x.getAddressRole() + " " + refs.addressCode(x.getAddressId())
                + (Boolean.TRUE.equals(x.isDefault()) ? " (default)" : "");
    }
}
