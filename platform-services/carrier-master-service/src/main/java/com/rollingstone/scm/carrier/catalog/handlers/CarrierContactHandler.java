package com.rollingstone.scm.carrier.catalog.handlers;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.DetailHandler;
import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.Lookups;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierContact;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * A person or desk at a carrier: dispatch (tenders), claims (damage), billing (freight invoices), safety, after hours.
 * Reachable by e-mail or phone, at least one. Name, e-mail and phone are redacted in history and events.
 */
@Component
public class CarrierContactHandler extends DetailHandler<CarrierContact, Requests.CarrierContactRequest> {

    private final CarrierContact.Repository repository;
    private final CarrierRefs refs;

    public CarrierContactHandler(Lookups lookups, CarrierContact.Repository repository, CarrierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.CARRIER_CONTACT; }
    @Override public Class<Requests.CarrierContactRequest> requestType() { return Requests.CarrierContactRequest.class; }
    @Override public CarrierContact.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.options("contactRole", "Role", Rules.CONTACT_ROLES, null),
                FieldSpec.text("contactName", "Name", true, "A person or a desk, e.g. Dispatch Chicago"),
                FieldSpec.text("email", "E-mail", false, "E-mail or phone, at least one"),
                FieldSpec.text("phone", "Phone", false, "e.g. +1 312 555 0100"));
    }

    @Override
    public CarrierContact create(String tenantId, Requests.CarrierContactRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        CarrierContact c = new CarrierContact(tenantId);
        c.setCarrierId(carrier.getId());
        fill(c, r);
        return c;
    }

    @Override
    public void apply(CarrierContact c, Requests.CarrierContactRequest r) {
        fill(c, r);
    }

    private void fill(CarrierContact c, Requests.CarrierContactRequest r) {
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
    protected void describe(CarrierContact c, Map<String, Object> v) {
        v.put("carrierCode", refs.carrierCode(c.getCarrierId()));
        v.put("contactRole", c.getContactRole());
        v.put("contactName", c.getContactName());
        v.put("email", c.getEmail());
        v.put("phone", c.getPhone());
    }

    @Override
    public List<GovernedEntity> parents(CarrierContact c) {
        return List.of(refs.carrierById(c.getCarrierId()));
    }

    @Override
    public Set<String> redactedFields() {
        return Set.of("contactName", "email", "phone");
    }

    @Override
    public String summary(CarrierContact c) {
        return refs.carrierCode(c.getCarrierId()) + " " + c.getContactRole() + " #" + c.getId();
    }
}
