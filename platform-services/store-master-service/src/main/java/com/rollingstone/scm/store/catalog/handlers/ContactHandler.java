package com.rollingstone.scm.store.catalog.handlers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.store.catalog.CodedHandler;
import com.rollingstone.scm.store.catalog.DetailHandler;
import com.rollingstone.scm.store.catalog.FieldSpec;
import com.rollingstone.scm.store.catalog.Lookups;
import com.rollingstone.scm.store.catalog.MasterType;
import com.rollingstone.scm.store.catalog.Requests;
import com.rollingstone.scm.store.catalog.TypeHandler;
import com.rollingstone.scm.store.common.error.ApiException;
import com.rollingstone.scm.store.model.*;
import com.rollingstone.scm.store.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.store.remote.OwnerServices;
import com.rollingstone.scm.store.remote.OwnerServices.Ref;

/** A person or desk at a store. Name, e-mail and phone are personal data: redacted in history and events. */
@Component
public class ContactHandler extends DetailHandler<StoreContact, Requests.ContactRequest> {

    private final StoreContact.Repository repository;
    private final StoreRefs refs;

    public ContactHandler(Lookups lookups, StoreContact.Repository repository, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.CONTACT; }
    @Override public Class<Requests.ContactRequest> requestType() { return Requests.ContactRequest.class; }
    @Override public StoreContact.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.options("contactRole", "Role", Rules.CONTACT_ROLES, null),
                FieldSpec.text("contactName", "Name", true, "A person or a desk, e.g. Receiving desk"),
                FieldSpec.text("email", "E-mail", false, "E-mail or phone, at least one"),
                FieldSpec.text("phone", "Phone", false, "e.g. +1 312 555 0100"));
    }

    @Override
    public StoreContact create(String tenantId, Requests.ContactRequest r) {
        StoreContact c = new StoreContact(tenantId);
        c.setStoreId(refs.store(tenantId, r.storeCode()).getId());
        fill(c, r);
        return c;
    }

    @Override
    public void apply(StoreContact c, Requests.ContactRequest r) {
        fill(c, r);
    }

    private void fill(StoreContact c, Requests.ContactRequest r) {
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
    protected void describe(StoreContact c, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(c.getStoreId()));
        v.put("contactRole", c.getContactRole());
        v.put("contactName", c.getContactName());
        v.put("email", c.getEmail());
        v.put("phone", c.getPhone());
    }

    @Override
    public List<GovernedEntity> parents(StoreContact c) {
        return List.of(refs.storeById(c.getStoreId()));
    }

    @Override
    public Set<String> redactedFields() {
        return Set.of("contactName", "email", "phone");
    }

    @Override
    public String summary(StoreContact c) {
        return refs.storeCode(c.getStoreId()) + " " + c.getContactRole() + " #" + c.getId();
    }
}
