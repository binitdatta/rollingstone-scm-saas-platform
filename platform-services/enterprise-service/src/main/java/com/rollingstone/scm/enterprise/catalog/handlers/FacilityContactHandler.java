package com.rollingstone.scm.enterprise.catalog.handlers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.enterprise.catalog.CodedHandler;
import com.rollingstone.scm.enterprise.catalog.DetailHandler;
import com.rollingstone.scm.enterprise.catalog.FieldSpec;
import com.rollingstone.scm.enterprise.catalog.Lookups;
import com.rollingstone.scm.enterprise.catalog.MasterType;
import com.rollingstone.scm.enterprise.catalog.Requests;
import com.rollingstone.scm.enterprise.common.error.ApiException;
import com.rollingstone.scm.enterprise.model.*;
import com.rollingstone.scm.enterprise.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.enterprise.reference.ReferenceDataClient;
import com.rollingstone.scm.enterprise.reference.ReferenceDataClient.Ref;

/** Someone to contact at a facility (SITE_MANAGER, DOCK_OFFICE, SECURITY ...); needs an email or a phone. */
@Component
public class FacilityContactHandler extends DetailHandler<FacilityContact, Requests.FacilityContactRequest> {

    private final FacilityContact.Repository repository;
    private final Facility.Repository facilities;

    public FacilityContactHandler(Lookups lookups, FacilityContact.Repository repository, Facility.Repository facilities) {
        super(lookups);
        this.repository = repository;
        this.facilities = facilities;
    }

    @Override public MasterType type() { return MasterType.FACILITY_CONTACT; }
    @Override public Class<Requests.FacilityContactRequest> requestType() { return Requests.FacilityContactRequest.class; }
    @Override public FacilityContact.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("facilityCode", "Facility", MasterType.FACILITY, null).fixed(),
                FieldSpec.text("contactRole", "Role", true, "SITE_MANAGER, DOCK_OFFICE, SECURITY, RECEIVING ..."),
                FieldSpec.text("displayName", "Name", true, "A person or a desk"),
                FieldSpec.text("email", "Email", false, null),
                FieldSpec.text("phone", "Phone", false, "+1 312 555 0100"));
    }

    @Override
    public FacilityContact create(String tenantId, Requests.FacilityContactRequest r) {
        FacilityContact c = new FacilityContact(tenantId);
        apply(c, r);
        return c;
    }

    @Override
    public void apply(FacilityContact c, Requests.FacilityContactRequest r) {
        Facility f = lookups.require(facilities, c.getTenantId(), r.facilityCode(), MasterType.FACILITY, "facilityCode");
        String email = blankToNull(r.email());
        String phone = blankToNull(r.phone());
        if (email == null && phone == null) {
            throw new ApiException.BusinessRule("CONTACT_CHANNEL_REQUIRED", "A contact needs an email or a phone number");
        }
        c.update(f.getId(), r.contactRole(), r.displayName().trim(), email == null ? null : email.toLowerCase(java.util.Locale.ROOT), phone);
    }

    @Override
    protected void describe(FacilityContact c, Map<String, Object> v) {
        v.put("facilityCode", lookups.code(facilities, c.getFacilityId()));
        v.put("contactRole", c.getContactRole());
        v.put("displayName", c.getDisplayName());
        v.put("email", c.getEmail());
        v.put("phone", c.getPhone());
    }

    @Override
    public List<GovernedEntity> parents(FacilityContact c) {
        return List.of(facilities.findById(c.getFacilityId()).orElseThrow());
    }

    @Override
    public String summary(FacilityContact c) {
        return lookups.code(facilities, c.getFacilityId()) + " " + c.getContactRole() + ": " + c.getDisplayName();
    }
}
