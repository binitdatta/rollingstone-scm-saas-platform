package com.rollingstone.scm.customer.catalog.handlers;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.CodedHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerGroup;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;

/** Customer groups (segments). The standard ones come from the platform template; a tenant may add its own. */
@Component
public class CustomerGroupHandler extends CodedHandler<CustomerGroup, Requests.SimpleRequest> {

    private final CustomerGroup.Repository repository;
    private final Customer.Repository customers;

    public CustomerGroupHandler(Lookups lookups, CustomerGroup.Repository repository, Customer.Repository customers) {
        super(lookups);
        this.repository = repository;
        this.customers = customers;
    }

    @Override public MasterType type() { return MasterType.CUSTOMER_GROUP; }
    @Override public Class<Requests.SimpleRequest> requestType() { return Requests.SimpleRequest.class; }
    @Override public CustomerGroup.Repository repository() { return repository; }
    @Override protected CustomerGroup newEntity(String tenantId, String code) { return new CustomerGroup(tenantId, code); }
    @Override protected List<FieldSpec> typeFields() { return List.of(); }
    @Override protected void applyFields(CustomerGroup e, Requests.SimpleRequest r) { }
    @Override protected void describe(CustomerGroup e, Map<String, Object> v) { }

    @Override
    public long activeDependents(CustomerGroup g) {
        return customers.countByTenantIdAndGroupIdAndLifecycleStatus(g.getTenantId(), g.getId(), Lifecycle.ACTIVE);
    }
}
