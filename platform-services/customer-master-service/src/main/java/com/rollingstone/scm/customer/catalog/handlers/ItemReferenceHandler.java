package com.rollingstone.scm.customer.catalog.handlers;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.CustomerAccount;
import com.rollingstone.scm.customer.model.CustomerItemReference;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.remote.OwnerServices;
import com.rollingstone.scm.customer.remote.OwnerServices.Ref;

/**
 * The customer's own code for one of our items on an account: what their purchase orders and EDI 850s say ("their
 * 88231 is our COLA-330-CAN"). One customer item code per account; the item comes from item-service, and the unit they
 * order in must be the item's base unit or one of its ACTIVE packaging levels (CS24), so order capture can convert.
 */
@Component
public class ItemReferenceHandler extends DetailHandler<CustomerItemReference, Requests.ItemReferenceRequest> {

    private final CustomerItemReference.Repository repository;
    private final CustomerRefs refs;
    private final OwnerServices owners;

    public ItemReferenceHandler(Lookups lookups, CustomerItemReference.Repository repository, CustomerRefs refs, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.ITEM_REFERENCE; }
    @Override public Class<Requests.ItemReferenceRequest> requestType() { return Requests.ItemReferenceRequest.class; }
    @Override public CustomerItemReference.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("accountNumber", "Account number", true, null).fixed(),
                FieldSpec.text("customerItemCode", "Customer's item code", true, "As on their purchase orders").fixed(),
                FieldSpec.text("itemCode", "Our item", true, "Item code from the item master, e.g. COLA-330-CAN").locked(),
                FieldSpec.text("customerUomCode", "Unit they order in", false, "The item's base unit or a packaging level, e.g. CS24"));
    }

    @Override
    public CustomerItemReference create(String tenantId, Requests.ItemReferenceRequest r) {
        CustomerAccount account = refs.account(tenantId, r.accountNumber());
        String code = r.customerItemCode().trim();
        repository.findByTenantIdAndAccountIdAndCustomerItemCode(tenantId, account.getId(), code).ifPresent(o -> {
            throw new ApiException.Conflict("CUSTOMER_ITEM_CODE_EXISTS", "On account " + account.getAccountNumber() + " the customer's code "
                    + code + " already means " + o.getItemRef() + " (#" + o.getId() + ")");
        });
        CustomerItemReference x = new CustomerItemReference(tenantId);
        x.setAccountId(account.getId());
        x.setCustomerItemCode(code);
        fill(x, r);
        return x;
    }

    @Override
    public void apply(CustomerItemReference x, Requests.ItemReferenceRequest r) {
        fill(x, r);
    }

    private void fill(CustomerItemReference x, Requests.ItemReferenceRequest r) {
        String item = r.itemCode().trim().toUpperCase(Locale.ROOT);
        String uom = Rules.upper(r.customerUomCode());
        boolean itemChanged = !item.equals(x.getItemRef());
        if (itemChanged) {
            owners.requireActive(x.getTenantId(), List.of(Ref.item(item, "itemCode")));
        }
        if (uom != null && (itemChanged || !uom.equals(x.getCustomerUomCode()))) {
            owners.itemUnits(x.getTenantId(), item).ifPresent(units -> {
                if (!uom.equals(units.baseUomCode()) && !units.activePackaging().containsKey(uom)) {
                    List<String> allowed = new ArrayList<>();
                    allowed.add(units.baseUomCode());
                    allowed.addAll(units.activePackaging().keySet());
                    throw new ApiException.BusinessRule("UOM_NOT_FOR_ITEM", item + " is sold in " + String.join(", ", allowed)
                            + ", not " + uom + " (the base unit or an ACTIVE packaging level in the item master)");
                }
            });
        }
        x.setItemRef(item);
        x.setCustomerUomCode(uom);
    }

    @Override
    protected void describe(CustomerItemReference x, Map<String, Object> v) {
        v.put("accountNumber", refs.accountNumber(x.getAccountId()));
        v.put("customerItemCode", x.getCustomerItemCode());
        v.put("itemCode", x.getItemRef());
        v.put("customerUomCode", x.getCustomerUomCode());
    }

    @Override
    public List<GovernedEntity> parents(CustomerItemReference x) {
        return List.of(refs.accountById(x.getAccountId()));
    }

    @Override
    public String summary(CustomerItemReference x) {
        return refs.accountNumber(x.getAccountId()) + " " + x.getCustomerItemCode() + " = " + x.getItemRef();
    }
}
