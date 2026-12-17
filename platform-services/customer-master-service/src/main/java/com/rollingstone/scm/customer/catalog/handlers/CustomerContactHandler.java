package com.rollingstone.scm.customer.catalog.handlers;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerContact;
import com.rollingstone.scm.customer.model.GovernedEntity;

/**
 * A person to talk to at the customer (ordering, accounts payable, receiving...). Reachable by e-mail or phone, at
 * least one. Name, e-mail and phone are personal data: redacted in history and events, erased on an ERASURE request.
 */
@Component
public class CustomerContactHandler extends DetailHandler<CustomerContact, Requests.CustomerContactRequest> {

    private final CustomerContact.Repository repository;
    private final CustomerRefs refs;

    public CustomerContactHandler(Lookups lookups, CustomerContact.Repository repository, CustomerRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.CUSTOMER_CONTACT; }
    @Override public Class<Requests.CustomerContactRequest> requestType() { return Requests.CustomerContactRequest.class; }
    @Override public CustomerContact.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("customerCode", "Customer", MasterType.CUSTOMER, null).fixed(),
                FieldSpec.text("contactCode", "Contact code", true, "e.g. AP-1 or ORDERS").fixed(),
                FieldSpec.text("contactName", "Name", true, null),
                FieldSpec.text("email", "E-mail", false, "E-mail or phone, at least one"),
                FieldSpec.text("phone", "Phone", false, "e.g. +1 312 555 0100"),
                FieldSpec.options("contactRole", "Role", Rules.CONTACT_ROLES, null));
    }

    @Override
    public CustomerContact create(String tenantId, Requests.CustomerContactRequest r) {
        CustomerContact c = new CustomerContact(tenantId);
        Customer customer = refs.customer(tenantId, r.customerCode());
        String code = r.contactCode().trim().toUpperCase(Locale.ROOT);
        repository.findByTenantIdAndCustomerIdAndContactCode(tenantId, customer.getId(), code).ifPresent(o -> {
            throw new ApiException.Conflict("CONTACT_CODE_EXISTS", "Customer " + customer.getCode() + " already has a contact " + code
                    + " (#" + o.getId() + ")");
        });
        c.setCustomerId(customer.getId());
        c.setContactCode(code);
        fill(c, r);
        return c;
    }

    @Override
    public void apply(CustomerContact c, Requests.CustomerContactRequest r) {
        fill(c, r);
    }

    private void fill(CustomerContact c, Requests.CustomerContactRequest r) {
        String email = blankToNull(r.email());
        String phone = blankToNull(r.phone());
        if (email == null && phone == null) {
            throw new ApiException.BusinessRule("CONTACT_CHANNEL_REQUIRED", "A contact needs an e-mail or a phone number (or both)");
        }
        c.setContactRole(Rules.oneOf(r.contactRole(), Rules.CONTACT_ROLES, "contactRole"));
        c.setContactName(r.contactName().trim());
        c.setEmail(email == null ? null : email.toLowerCase(Locale.ROOT));
        c.setPhone(phone);
    }

    @Override
    protected void describe(CustomerContact c, Map<String, Object> v) {
        v.put("customerCode", refs.customerCode(c.getCustomerId()));
        v.put("contactCode", c.getContactCode());
        v.put("contactName", c.getContactName());
        v.put("email", c.getEmail());
        v.put("phone", c.getPhone());
        v.put("contactRole", c.getContactRole());
    }

    @Override
    public List<GovernedEntity> parents(CustomerContact c) {
        return List.of(refs.customerById(c.getCustomerId()));
    }

    @Override
    public Set<String> redactedFields() {
        return Set.of("contactName", "email", "phone");
    }

    @Override
    public String summary(CustomerContact c) {
        return refs.customerCode(c.getCustomerId()) + "/" + c.getContactCode() + " (" + c.getContactRole() + ")";
    }

    /** Used by erasure. The schema needs an e-mail or a phone, so a placeholder address that can never receive mail stays. */
    static void erase(CustomerContact c) {
        c.setContactName("[erased]");
        c.setEmail("erased-" + c.getId() + "@example.invalid");
        c.setPhone(null);
    }
}
