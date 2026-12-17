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
import com.rollingstone.scm.customer.model.CustomerShippingPreference;
import com.rollingstone.scm.customer.model.GovernedEntity;

/**
 * How an account wants its orders shipped: a preferred carrier and service (free codes until a carrier master exists),
 * ship complete (hold the order until every line can go) and instructions for the driver. One per account: change it,
 * do not add a second one. A service level only means something with its carrier.
 */
@Component
public class ShippingPreferenceHandler extends DetailHandler<CustomerShippingPreference, Requests.ShippingPreferenceRequest> {

    private final CustomerShippingPreference.Repository repository;
    private final CustomerRefs refs;

    public ShippingPreferenceHandler(Lookups lookups, CustomerShippingPreference.Repository repository, CustomerRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.SHIPPING_PREFERENCE; }
    @Override public Class<Requests.ShippingPreferenceRequest> requestType() { return Requests.ShippingPreferenceRequest.class; }
    @Override public CustomerShippingPreference.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("accountNumber", "Account number", true, "One preference per account").fixed(),
                FieldSpec.text("carrierCode", "Carrier", false, "e.g. UPS, FEDEX, DHL"),
                FieldSpec.text("serviceCode", "Service", false, "Needs a carrier, e.g. GROUND, NEXT_DAY"),
                FieldSpec.bool("shipComplete", "Ship complete", "Hold the order until every line can ship"),
                FieldSpec.text("shippingInstruction", "Instructions", false, "e.g. Dock 4, call 30 minutes ahead"));
    }

    @Override
    public CustomerShippingPreference create(String tenantId, Requests.ShippingPreferenceRequest r) {
        CustomerShippingPreference p = new CustomerShippingPreference(tenantId);
        Long accountId = refs.account(tenantId, r.accountNumber()).getId();
        repository.findByTenantIdAndAccountId(tenantId, accountId).stream().findFirst().ifPresent(o -> {
            throw new ApiException.Conflict("SHIPPING_PREFERENCE_EXISTS", "Account " + r.accountNumber().trim()
                    + " already has its shipping preference (#" + o.getId() + ", " + o.getLifecycleStatus() + "); change that one");
        });
        p.setAccountId(accountId);
        fill(p, r);
        return p;
    }

    @Override
    public void apply(CustomerShippingPreference p, Requests.ShippingPreferenceRequest r) {
        fill(p, r);
    }

    private void fill(CustomerShippingPreference p, Requests.ShippingPreferenceRequest r) {
        String carrier = Rules.upper(r.carrierCode());
        String service = Rules.upper(r.serviceCode());
        if (service != null && carrier == null) {
            throw new ApiException.BusinessRule("CARRIER_REQUIRED", "Service " + service + " needs its carrier (carrierCode)");
        }
        p.setCarrierRef(carrier);
        p.setServiceRef(service);
        p.setShipComplete(Boolean.TRUE.equals(r.shipComplete()));
        p.setShippingInstruction(blankToNull(r.shippingInstruction()));
    }

    @Override
    protected void describe(CustomerShippingPreference p, Map<String, Object> v) {
        v.put("accountNumber", refs.accountNumber(p.getAccountId()));
        v.put("carrierCode", p.getCarrierRef());
        v.put("serviceCode", p.getServiceRef());
        v.put("shipComplete", p.isShipComplete());
        v.put("shippingInstruction", p.getShippingInstruction());
    }

    @Override
    public List<GovernedEntity> parents(CustomerShippingPreference p) {
        return List.of(refs.accountById(p.getAccountId()));
    }

    @Override
    public String summary(CustomerShippingPreference p) {
        return refs.accountNumber(p.getAccountId()) + " " + (p.getCarrierRef() == null ? "any carrier" : p.getCarrierRef())
                + (p.getServiceRef() == null ? "" : " " + p.getServiceRef()) + (Boolean.TRUE.equals(p.isShipComplete()) ? ", ship complete" : "");
    }
}
