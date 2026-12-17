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
import com.rollingstone.scm.customer.model.CustomerServiceProfile;
import com.rollingstone.scm.customer.model.GovernedEntity;

/**
 * The service level an account is promised for a period: priority (1 = first served), days to deliver, whether a
 * shipment may be split, whether short lines are backordered, whether delivery needs a signature. One profile per
 * account at a time: periods may not overlap.
 */
@Component
public class ServiceProfileHandler extends DetailHandler<CustomerServiceProfile, Requests.ServiceProfileRequest> {

    private final CustomerServiceProfile.Repository repository;
    private final CustomerRefs refs;

    public ServiceProfileHandler(Lookups lookups, CustomerServiceProfile.Repository repository, CustomerRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.SERVICE_PROFILE; }
    @Override public Class<Requests.ServiceProfileRequest> requestType() { return Requests.ServiceProfileRequest.class; }
    @Override public CustomerServiceProfile.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("accountNumber", "Account number", true, null).fixed(),
                FieldSpec.text("profileCode", "Profile", true, "e.g. STANDARD, PREMIUM, NEXT_DAY"),
                FieldSpec.number("priority", "Priority", true, "1 = served first .. 9"),
                FieldSpec.number("deliveryDays", "Days to deliver", true, "Promised working days from order to delivery"),
                FieldSpec.bool("partialShipAllowed", "Partial shipments allowed", null),
                FieldSpec.bool("backorderAllowed", "Backorders allowed", null),
                FieldSpec.bool("signatureRequired", "Signature on delivery", null),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null).locked(),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open-ended"));
    }

    @Override
    public CustomerServiceProfile create(String tenantId, Requests.ServiceProfileRequest r) {
        CustomerServiceProfile p = new CustomerServiceProfile(tenantId);
        p.setAccountId(refs.account(tenantId, r.accountNumber()).getId());
        fill(p, r);
        return p;
    }

    @Override
    public void apply(CustomerServiceProfile p, Requests.ServiceProfileRequest r) {
        fill(p, r);
    }

    private void fill(CustomerServiceProfile p, Requests.ServiceProfileRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        repository.findByTenantIdAndAccountId(p.getTenantId(), p.getAccountId()).stream()
                .filter(o -> !o.getId().equals(p.getId()) && (Rules.live(o) || o.getValidFrom().equals(r.validFrom()))
                        && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("SERVICE_PROFILE_OVERLAP", "Account " + refs.accountNumber(p.getAccountId())
                            + " already has service profile " + o.getProfileCode() + " from " + o.getValidFrom()
                            + (o.getValidTo() == null ? " (open-ended)" : " to " + o.getValidTo()) + " (#" + o.getId() + ")");
                });
        p.setProfileCode(r.profileCode().trim().toUpperCase(Locale.ROOT));
        p.setPriority(r.priority());
        p.setDeliveryDays(r.deliveryDays());
        p.setPartialShipAllowed(Boolean.TRUE.equals(r.partialShipAllowed()));
        p.setBackorderAllowed(Boolean.TRUE.equals(r.backorderAllowed()));
        p.setSignatureRequired(Boolean.TRUE.equals(r.signatureRequired()));
        p.setValidFrom(r.validFrom());
        p.setValidTo(r.validTo());
    }

    @Override
    protected void describe(CustomerServiceProfile p, Map<String, Object> v) {
        v.put("accountNumber", refs.accountNumber(p.getAccountId()));
        v.put("profileCode", p.getProfileCode());
        v.put("priority", p.getPriority());
        v.put("deliveryDays", p.getDeliveryDays());
        v.put("partialShipAllowed", p.isPartialShipAllowed());
        v.put("backorderAllowed", p.isBackorderAllowed());
        v.put("signatureRequired", p.isSignatureRequired());
        v.put("validFrom", p.getValidFrom());
        v.put("validTo", p.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(CustomerServiceProfile p) {
        return List.of(refs.accountById(p.getAccountId()));
    }

    @Override
    public String summary(CustomerServiceProfile p) {
        return refs.accountNumber(p.getAccountId()) + " " + p.getProfileCode() + " from " + p.getValidFrom();
    }
}
