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
 * A supplier: legal identity, registration and category. Two separate states:
 * <ul>
 *   <li>the governed life cycle (DRAFT, ACTIVE ...): is the master record correct and approved;</li>
 *   <li>the qualification status (PENDING, QUALIFIED, REJECTED, SUSPENDED): may the tenant buy from it. It is never
 *       edited directly; it follows approved qualifications and critical risk assessments ({@link QualificationStatus}).</li>
 * </ul>
 * Before it becomes ACTIVE a supplier needs a REGISTERED address and a contact. The tax id is never stored: only a
 * reference into the secrets vault, and that reference is redacted in history and events.
 */
@Component
public class SupplierHandler extends CodedHandler<Supplier, Requests.SupplierRequest> {

    private final Supplier.Repository repository;
    private final SupplierCategory.Repository categories;
    private final SupplierAddress.Repository addresses;
    private final SupplierContact.Repository contacts;
    private final SupplierContract.Repository contracts;
    private final SupplierItem.Repository items;
    private final OwnerServices owners;

    public SupplierHandler(Lookups lookups, Supplier.Repository repository, SupplierCategory.Repository categories, SupplierAddress.Repository addresses,
                           SupplierContact.Repository contacts, SupplierContract.Repository contracts, SupplierItem.Repository items, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.categories = categories;
        this.addresses = addresses;
        this.contacts = contacts;
        this.contracts = contracts;
        this.items = items;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER; }
    @Override public Class<Requests.SupplierRequest> requestType() { return Requests.SupplierRequest.class; }
    @Override public Supplier.Repository repository() { return repository; }

    @Override
    protected Supplier newEntity(String tenantId, String code) {
        Supplier s = new Supplier(tenantId, code);
        s.qualify(Supplier.Qualification.PENDING);
        return s;
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.ref("categoryCode", "Category", MasterType.SUPPLIER_CATEGORY, null),
                FieldSpec.text("legalName", "Legal name", true, "As registered, e.g. Northwind Packaging GmbH").locked(),
                FieldSpec.text("registrationCountry", "Country of registration", true, "ISO alpha-2, checked with reference data").locked(),
                FieldSpec.text("registrationNumber", "Registration number", false, "Company register number, e.g. HRB 123456").locked(),
                FieldSpec.text("taxIdentifierRef", "Tax id (vault reference)", false, "vault://... - never the tax number itself"));
    }

    @Override
    protected void applyFields(Supplier s, Requests.SupplierRequest r) {
        SupplierCategory category = lookups.require(categories, s.getTenantId(), r.categoryCode(), MasterType.SUPPLIER_CATEGORY, "categoryCode");
        String tax = Rules.secretRef(r.taxIdentifierRef(), "taxIdentifierRef");
        if (!r.registrationCountry().equals(s.getRegistrationCountry())) {
            owners.requireActive(s.getTenantId(), List.of(Ref.country(r.registrationCountry(), "registrationCountry")));
        }
        s.update(category.getId(), r.legalName().trim(), r.registrationCountry(), blankToNull(r.registrationNumber()), tax);
    }

    @Override
    protected void describe(Supplier s, Map<String, Object> v) {
        v.put("categoryCode", lookups.code(categories, s.getCategoryId()));
        v.put("legalName", s.getLegalName());
        v.put("registrationCountry", s.getRegistrationCountry());
        v.put("registrationNumber", s.getRegistrationNumber());
        v.put("taxIdentifierRef", s.getTaxIdentifierRef());
        v.put("qualificationStatus", s.getQualificationStatus() == null ? null : s.getQualificationStatus().name());
    }

    @Override
    public List<GovernedEntity> parents(Supplier s) {
        return List.of(categories.findById(s.getCategoryId()).orElseThrow());
    }

    @Override
    public void readyToActivate(Supplier s) {
        List<String> missing = new ArrayList<>();
        boolean registered = addresses.findByTenantIdAndSupplierId(s.getTenantId(), s.getId()).stream()
                .anyMatch(a -> Rules.PENDING_OR_ACTIVE.contains(a.getLifecycleStatus()) && "REGISTERED".equals(a.getAddressType()));
        if (!registered) {
            missing.add("a REGISTERED address");
        }
        if (contacts.countByTenantIdAndSupplierIdAndLifecycleStatusIn(s.getTenantId(), s.getId(), Rules.PENDING_OR_ACTIVE) == 0) {
            missing.add("a contact");
        }
        if (!missing.isEmpty()) {
            throw new ApiException.BusinessRule("SUPPLIER_NOT_READY", "Supplier " + s.getCode() + " cannot become ACTIVE yet: it needs "
                    + String.join(" and ", missing) + " (DRAFT is enough; they are approved after the supplier)");
        }
    }

    @Override
    public long activeDependents(Supplier s) {
        return contracts.countByTenantIdAndSupplierIdAndLifecycleStatus(s.getTenantId(), s.getId(), Lifecycle.ACTIVE)
                + items.countByTenantIdAndSupplierIdAndLifecycleStatus(s.getTenantId(), s.getId(), Lifecycle.ACTIVE);
    }

    @Override
    public Set<String> redactedFields() {
        return Set.of("taxIdentifierRef");
    }
}
