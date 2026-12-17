package com.rollingstone.scm.customer.catalog.handlers;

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
import com.rollingstone.scm.customer.model.CustomerReturnPolicy;
import com.rollingstone.scm.customer.model.GovernedEntity;

/**
 * How long an account may return goods after delivery, and whether returns need an authorization (RMA) first.
 * One policy per account at a time: periods may not overlap.
 */
@Component
public class ReturnPolicyHandler extends DetailHandler<CustomerReturnPolicy, Requests.ReturnPolicyRequest> {

    private final CustomerReturnPolicy.Repository repository;
    private final CustomerRefs refs;

    public ReturnPolicyHandler(Lookups lookups, CustomerReturnPolicy.Repository repository, CustomerRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.RETURN_POLICY; }
    @Override public Class<Requests.ReturnPolicyRequest> requestType() { return Requests.ReturnPolicyRequest.class; }
    @Override public CustomerReturnPolicy.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("accountNumber", "Account number", true, null).fixed(),
                FieldSpec.text("policyCode", "Policy", true, "e.g. STANDARD_30, NO_RETURNS"),
                FieldSpec.number("returnDays", "Days to return", true, "0 = no returns, at most 365"),
                FieldSpec.bool("authorizationRequired", "Return authorization (RMA) required", null),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null).locked(),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open-ended"));
    }

    @Override
    public CustomerReturnPolicy create(String tenantId, Requests.ReturnPolicyRequest r) {
        CustomerReturnPolicy p = new CustomerReturnPolicy(tenantId);
        p.setAccountId(refs.account(tenantId, r.accountNumber()).getId());
        fill(p, r);
        return p;
    }

    @Override
    public void apply(CustomerReturnPolicy p, Requests.ReturnPolicyRequest r) {
        fill(p, r);
    }

    private void fill(CustomerReturnPolicy p, Requests.ReturnPolicyRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        repository.findByTenantIdAndAccountId(p.getTenantId(), p.getAccountId()).stream()
                .filter(o -> !o.getId().equals(p.getId()) && (Rules.live(o) || o.getValidFrom().equals(r.validFrom()))
                        && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("RETURN_POLICY_OVERLAP", "Account " + refs.accountNumber(p.getAccountId())
                            + " already has return policy " + o.getPolicyCode() + " from " + o.getValidFrom()
                            + (o.getValidTo() == null ? " (open-ended)" : " to " + o.getValidTo()) + " (#" + o.getId() + ")");
                });
        p.setPolicyCode(r.policyCode().trim().toUpperCase(Locale.ROOT));
        p.setReturnDays(r.returnDays());
        p.setAuthorizationRequired(Boolean.TRUE.equals(r.authorizationRequired()));
        p.setValidFrom(r.validFrom());
        p.setValidTo(r.validTo());
    }

    @Override
    protected void describe(CustomerReturnPolicy p, Map<String, Object> v) {
        v.put("accountNumber", refs.accountNumber(p.getAccountId()));
        v.put("policyCode", p.getPolicyCode());
        v.put("returnDays", p.getReturnDays());
        v.put("authorizationRequired", p.isAuthorizationRequired());
        v.put("validFrom", p.getValidFrom());
        v.put("validTo", p.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(CustomerReturnPolicy p) {
        return List.of(refs.accountById(p.getAccountId()));
    }

    @Override
    public String summary(CustomerReturnPolicy p) {
        return refs.accountNumber(p.getAccountId()) + " " + p.getPolicyCode() + " (" + p.getReturnDays() + " days)";
    }
}
