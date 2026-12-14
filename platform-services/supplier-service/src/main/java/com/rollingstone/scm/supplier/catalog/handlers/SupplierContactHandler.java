package com.rollingstone.scm.supplier.catalog.handlers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.supplier.catalog.CodedHandler;
import com.rollingstone.scm.supplier.catalog.DetailHandler;
import com.rollingstone.scm.supplier.catalog.FieldSpec;
import com.rollingstone.scm.supplier.catalog.Lookups;
import com.rollingstone.scm.supplier.catalog.MasterType;
import com.rollingstone.scm.supplier.catalog.Requests;
import com.rollingstone.scm.supplier.common.error.ApiException;
import com.rollingstone.scm.supplier.model.*;
import com.rollingstone.scm.supplier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.supplier.remote.OwnerServices;
import com.rollingstone.scm.supplier.remote.OwnerServices.Ref;

/**
 * A person at a supplier: commercial, escalation, quality, logistics, finance or technical. Needs an e-mail or a
 * phone. E-mail and phone are personal data: they are returned to readers of the record but written to history and
 * events as "[redacted]".
 */
@Component
public class SupplierContactHandler extends DetailHandler<SupplierContact, Requests.SupplierContactRequest> {

    private final SupplierContact.Repository repository;
    private final SupplierRefs refs;

    public SupplierContactHandler(Lookups lookups, SupplierContact.Repository repository, SupplierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_CONTACT; }
    @Override public Class<Requests.SupplierContactRequest> requestType() { return Requests.SupplierContactRequest.class; }
    @Override public SupplierContact.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.text("siteCode", "Site", false, "Empty = the supplier as a whole").fixed(),
                FieldSpec.options("contactRole", "Role", Rules.CONTACT_ROLES, null),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.text("email", "E-mail", false, "E-mail or phone is required"),
                FieldSpec.text("phone", "Phone", false, "+49 89 1234567"));
    }

    @Override
    public SupplierContact create(String tenantId, Requests.SupplierContactRequest r) {
        SupplierContact c = new SupplierContact(tenantId);
        fill(c, r);
        return c;
    }

    @Override
    public void apply(SupplierContact c, Requests.SupplierContactRequest r) {
        fill(c, r);
    }

    private void fill(SupplierContact c, Requests.SupplierContactRequest r) {
        Supplier s = refs.supplier(c.getTenantId(), r.supplierCode());
        SupplierSite site = refs.siteOrNull(s, r.siteCode());
        String email = blankToNull(r.email());
        String phone = blankToNull(r.phone());
        if (email == null && phone == null) {
            throw new ApiException.BusinessRule("CONTACT_CHANNEL_REQUIRED", "A contact needs an e-mail or a phone number");
        }
        c.update(s.getId(), site == null ? null : site.getId(), Rules.oneOf(r.contactRole(), Rules.CONTACT_ROLES, "contactRole"),
                r.name().trim(), email == null ? null : email.toLowerCase(Locale.ROOT), phone);
    }

    @Override
    protected void describe(SupplierContact c, Map<String, Object> v) {
        v.put("supplierCode", refs.supplierCode(c.getSupplierId()));
        v.put("siteCode", refs.siteCode(c.getSiteId()));
        v.put("contactRole", c.getContactRole());
        v.put("name", c.getName());
        v.put("email", c.getEmail());
        v.put("phone", c.getPhone());
    }

    @Override
    public List<GovernedEntity> parents(SupplierContact c) {
        List<GovernedEntity> p = new ArrayList<>(List.of(refs.supplierById(c.getSupplierId())));
        if (c.getSiteId() != null) {
            p.add(refs.siteById(c.getSiteId()));
        }
        return p;
    }

    @Override
    public Set<String> redactedFields() {
        return Set.of("email", "phone");
    }

    @Override
    public String summary(SupplierContact c) {
        return refs.supplierCode(c.getSupplierId()) + " " + c.getContactRole() + " " + c.getName();
    }
}
