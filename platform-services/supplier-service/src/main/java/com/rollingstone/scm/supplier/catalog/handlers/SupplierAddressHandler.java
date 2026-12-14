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
 * An address of a supplier, optionally of one of its sites: REGISTERED (one per supplier), SHIPPING, BILLING or
 * REMITTANCE. Country and subdivision are checked with reference-data-service; a subdivision belongs to its country
 * (US-TX is not in DE).
 */
@Component
public class SupplierAddressHandler extends DetailHandler<SupplierAddress, Requests.SupplierAddressRequest> {

    private final SupplierAddress.Repository repository;
    private final SupplierRefs refs;
    private final OwnerServices owners;

    public SupplierAddressHandler(Lookups lookups, SupplierAddress.Repository repository, SupplierRefs refs, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_ADDRESS; }
    @Override public Class<Requests.SupplierAddressRequest> requestType() { return Requests.SupplierAddressRequest.class; }
    @Override public SupplierAddress.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.text("siteCode", "Site", false, "Empty = the supplier as a whole").fixed(),
                FieldSpec.options("addressType", "Address type", Rules.ADDRESS_TYPES, null).fixed(),
                FieldSpec.text("line1", "Address line 1", true, null),
                FieldSpec.text("line2", "Address line 2", false, null),
                FieldSpec.text("city", "City", true, null),
                FieldSpec.text("subdivision", "State / region", false, "ISO 3166-2, e.g. DE-BY"),
                FieldSpec.text("postalCode", "Postal code", false, null),
                FieldSpec.text("countryCode", "Country", true, "ISO alpha-2"));
    }

    @Override
    public SupplierAddress create(String tenantId, Requests.SupplierAddressRequest r) {
        SupplierAddress a = new SupplierAddress(tenantId);
        fill(a, r);
        return a;
    }

    @Override
    public void apply(SupplierAddress a, Requests.SupplierAddressRequest r) {
        fill(a, r);
    }

    private void fill(SupplierAddress a, Requests.SupplierAddressRequest r) {
        Supplier s = refs.supplier(a.getTenantId(), r.supplierCode());
        SupplierSite site = refs.siteOrNull(s, r.siteCode());
        String type = Rules.oneOf(r.addressType(), Rules.ADDRESS_TYPES, "addressType");
        if ("REGISTERED".equals(type)) {
            repository.findByTenantIdAndSupplierId(a.getTenantId(), s.getId()).stream()
                    .filter(o -> !o.getId().equals(a.getId()) && Rules.live(o) && "REGISTERED".equals(o.getAddressType()))
                    .findFirst().ifPresent(o -> {
                        throw new ApiException.Conflict("REGISTERED_ADDRESS_EXISTS", "Supplier " + s.getCode()
                                + " already has a registered address (#" + o.getId() + "); a company is registered in one place");
                    });
        }
        String subdivision = blankToNull(r.subdivision());
        if (subdivision != null) {
            subdivision = subdivision.toUpperCase(Locale.ROOT);
            if (!subdivision.startsWith(r.countryCode() + "-")) {
                throw new ApiException.BusinessRule("SUBDIVISION_COUNTRY_MISMATCH", "subdivision " + subdivision + " is not in country " + r.countryCode());
            }
        }
        List<Ref> check = new ArrayList<>();
        if (!r.countryCode().equals(a.getCountryCode())) {
            check.add(Ref.country(r.countryCode(), "countryCode"));
        }
        if (subdivision != null && !subdivision.equals(a.getSubdivision())) {
            check.add(Ref.subdivision(subdivision, "subdivision"));
        }
        owners.requireActive(a.getTenantId(), check);
        a.update(s.getId(), site == null ? null : site.getId(), type, r.line1().trim(), blankToNull(r.line2()), r.city().trim(), subdivision,
                blankToNull(r.postalCode()), r.countryCode());
    }

    @Override
    protected void describe(SupplierAddress a, Map<String, Object> v) {
        v.put("supplierCode", refs.supplierCode(a.getSupplierId()));
        v.put("siteCode", refs.siteCode(a.getSiteId()));
        v.put("addressType", a.getAddressType());
        v.put("line1", a.getLine1());
        v.put("line2", a.getLine2());
        v.put("city", a.getCity());
        v.put("subdivision", a.getSubdivision());
        v.put("postalCode", a.getPostalCode());
        v.put("countryCode", a.getCountryCode());
    }

    @Override
    public List<GovernedEntity> parents(SupplierAddress a) {
        List<GovernedEntity> p = new ArrayList<>(List.of(refs.supplierById(a.getSupplierId())));
        if (a.getSiteId() != null) {
            p.add(refs.siteById(a.getSiteId()));
        }
        return p;
    }

    @Override
    public String summary(SupplierAddress a) {
        return refs.supplierCode(a.getSupplierId()) + " " + a.getAddressType() + ", " + a.getCity() + " " + a.getCountryCode();
    }
}
