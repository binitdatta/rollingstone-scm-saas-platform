package com.rollingstone.scm.customer.catalog.handlers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerRelationship;
import com.rollingstone.scm.customer.model.GovernedEntity;

/**
 * A link between two customers for a period: CORPORATE_PARENT (ownership), BILL_TO_PARENT (the parent pays),
 * BUYING_GROUP (members buy on the group's terms) or FRANCHISE. A customer is never its own parent, links of one type
 * never form a loop (A over B over A), and a customer has one corporate parent at a time.
 */
@Component
public class RelationshipHandler extends DetailHandler<CustomerRelationship, Requests.RelationshipRequest> {

    private final CustomerRelationship.Repository repository;
    private final CustomerRefs refs;

    public RelationshipHandler(Lookups lookups, CustomerRelationship.Repository repository, CustomerRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.CUSTOMER_RELATIONSHIP; }
    @Override public Class<Requests.RelationshipRequest> requestType() { return Requests.RelationshipRequest.class; }
    @Override public CustomerRelationship.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("parentCustomerCode", "Parent customer", MasterType.CUSTOMER, null).fixed(),
                FieldSpec.ref("childCustomerCode", "Child customer", MasterType.CUSTOMER, null).fixed(),
                FieldSpec.options("relationshipType", "Relationship", Rules.RELATIONSHIP_TYPES, null).fixed(),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null).locked(),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open-ended"));
    }

    @Override
    public CustomerRelationship create(String tenantId, Requests.RelationshipRequest r) {
        Customer parent = refs.customer(tenantId, r.parentCustomerCode(), "parentCustomerCode");
        Customer child = refs.customer(tenantId, r.childCustomerCode(), "childCustomerCode");
        if (parent.getId().equals(child.getId())) {
            throw new ApiException.BusinessRule("SELF_RELATIONSHIP", "A customer cannot be its own parent (" + parent.getCode() + ")");
        }
        String type = Rules.oneOf(r.relationshipType(), Rules.RELATIONSHIP_TYPES, "relationshipType");
        Map<Long, List<Long>> childrenOf = new HashMap<>();
        for (CustomerRelationship o : repository.findByTenantIdAndRelationshipType(tenantId, type)) {
            if (Rules.live(o)) {
                childrenOf.computeIfAbsent(o.getParentCustomerId(), k -> new ArrayList<>()).add(o.getChildCustomerId());
            }
        }
        if (Rules.createsCycle(childrenOf, parent.getId(), child.getId())) {
            throw new ApiException.BusinessRule("RELATIONSHIP_CYCLE", child.getCode() + " is already above " + parent.getCode() + " as "
                    + type + "; linking " + parent.getCode() + " over " + child.getCode() + " would make a loop");
        }
        CustomerRelationship x = new CustomerRelationship(tenantId);
        x.setParentCustomerId(parent.getId());
        x.setChildCustomerId(child.getId());
        x.setRelationshipType(type);
        fill(x, r);
        return x;
    }

    @Override
    public void apply(CustomerRelationship x, Requests.RelationshipRequest r) {
        fill(x, r);
    }

    private void fill(CustomerRelationship x, Requests.RelationshipRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        for (CustomerRelationship o : repository.findByTenantIdAndChildCustomerId(x.getTenantId(), x.getChildCustomerId())) {
            if (o.getId().equals(x.getId()) || !o.getRelationshipType().equals(x.getRelationshipType())
                    || !(Rules.live(o) || o.getValidFrom().equals(r.validFrom()))
                    || !Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo())) {
                continue;
            }
            if (o.getParentCustomerId().equals(x.getParentCustomerId())) {
                throw new ApiException.Conflict("RELATIONSHIP_EXISTS", refs.customerCode(o.getParentCustomerId()) + " is already "
                        + x.getRelationshipType() + " of " + refs.customerCode(x.getChildCustomerId()) + " in that period (#" + o.getId() + ")");
            }
            if (Rules.CORPORATE_PARENT.equals(x.getRelationshipType())) {
                throw new ApiException.Conflict("CORPORATE_PARENT_EXISTS", refs.customerCode(x.getChildCustomerId()) + " is already owned by "
                        + refs.customerCode(o.getParentCustomerId()) + " from " + o.getValidFrom() + " (#" + o.getId()
                        + "); a company has one corporate parent at a time - end that link first");
            }
        }
        x.setValidFrom(r.validFrom());
        x.setValidTo(r.validTo());
    }

    @Override
    protected void describe(CustomerRelationship x, Map<String, Object> v) {
        v.put("parentCustomerCode", refs.customerCode(x.getParentCustomerId()));
        v.put("childCustomerCode", refs.customerCode(x.getChildCustomerId()));
        v.put("relationshipType", x.getRelationshipType());
        v.put("validFrom", x.getValidFrom());
        v.put("validTo", x.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(CustomerRelationship x) {
        return List.of(refs.customerById(x.getParentCustomerId()), refs.customerById(x.getChildCustomerId()));
    }

    @Override
    public String summary(CustomerRelationship x) {
        return refs.customerCode(x.getParentCustomerId()) + " " + x.getRelationshipType() + " of " + refs.customerCode(x.getChildCustomerId());
    }
}
