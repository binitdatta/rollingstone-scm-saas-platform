package com.rollingstone.scm.customer.catalog.handlers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.AccountAddress;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerAddress;
import com.rollingstone.scm.customer.model.CustomerAddress.ValidationStatus;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.customer.remote.OwnerServices;
import com.rollingstone.scm.customer.remote.OwnerServices.Ref;

/**
 * A postal address of a customer, known by the customer's own address code (HQ, DC-JOLIET). Approving it is the
 * address validation (validationStatus VALID); rejecting it marks it INVALID until it is corrected. The street lines
 * and coordinates are personal data for a person: redacted in history and events. Once ACTIVE the address cannot move:
 * orders and shipments refer to it, so a move is a new address.
 */
@Component
public class CustomerAddressHandler extends DetailHandler<CustomerAddress, Requests.CustomerAddressRequest> {

    private final CustomerAddress.Repository repository;
    private final AccountAddress.Repository accountAddresses;
    private final CustomerRefs refs;
    private final OwnerServices owners;

    public CustomerAddressHandler(Lookups lookups, CustomerAddress.Repository repository, AccountAddress.Repository accountAddresses,
                                  CustomerRefs refs, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.accountAddresses = accountAddresses;
        this.refs = refs;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.CUSTOMER_ADDRESS; }
    @Override public Class<Requests.CustomerAddressRequest> requestType() { return Requests.CustomerAddressRequest.class; }
    @Override public CustomerAddress.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("customerCode", "Customer", MasterType.CUSTOMER, null).fixed(),
                FieldSpec.text("addressCode", "Address code", true, "The customer's name for it, e.g. HQ or DC-JOLIET").fixed(),
                FieldSpec.text("line1", "Address line 1", true, null).locked(),
                FieldSpec.text("line2", "Address line 2", false, null).locked(),
                FieldSpec.text("city", "City", true, null).locked(),
                FieldSpec.text("subdivision", "State / region", false, "ISO 3166-2, e.g. US-IL").locked(),
                FieldSpec.text("postalCode", "Postal code", false, null).locked(),
                FieldSpec.text("countryCode", "Country", true, "ISO alpha-2").locked(),
                FieldSpec.decimal("latitude", "Latitude", false, "Both or neither, e.g. 41.525"),
                FieldSpec.decimal("longitude", "Longitude", false, "e.g. -88.0817"));
    }

    @Override
    public CustomerAddress create(String tenantId, Requests.CustomerAddressRequest r) {
        CustomerAddress a = new CustomerAddress(tenantId);
        Customer c = refs.customer(tenantId, r.customerCode());
        String code = r.addressCode().trim().toUpperCase(Locale.ROOT);
        repository.findByTenantIdAndCustomerIdAndAddressCode(tenantId, c.getId(), code).ifPresent(o -> {
            throw new ApiException.Conflict("ADDRESS_CODE_EXISTS", "Customer " + c.getCode() + " already has an address " + code
                    + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
        });
        a.setCustomerId(c.getId());
        a.setAddressCode(code);
        fill(a, r);
        return a;
    }

    @Override
    public void apply(CustomerAddress a, Requests.CustomerAddressRequest r) {
        fill(a, r);
    }

    private void fill(CustomerAddress a, Requests.CustomerAddressRequest r) {
        if ((r.latitude() == null) != (r.longitude() == null)) {
            throw new ApiException.BusinessRule("COORDINATES_INCOMPLETE", "Give latitude and longitude together, or neither");
        }
        String subdivision = Rules.upper(r.subdivision());
        if (subdivision != null && !subdivision.startsWith(r.countryCode() + "-")) {
            throw new ApiException.BusinessRule("SUBDIVISION_COUNTRY_MISMATCH", "subdivision " + subdivision + " is not in country " + r.countryCode());
        }
        List<Ref> check = new ArrayList<>();
        if (!r.countryCode().equals(a.getCountryCode())) {
            check.add(Ref.country(r.countryCode(), "countryCode"));
        }
        if (subdivision != null && !subdivision.equals(a.getSubdivision())) {
            check.add(Ref.subdivision(subdivision, "subdivision"));
        }
        owners.requireActive(a.getTenantId(), check);
        String line2 = blankToNull(r.line2());
        String postal = blankToNull(r.postalCode());
        boolean moved = !Objects.equals(a.getLine1(), r.line1().trim()) || !Objects.equals(a.getLine2(), line2)
                || !Objects.equals(a.getCity(), r.city().trim()) || !Objects.equals(a.getSubdivision(), subdivision)
                || !Objects.equals(a.getPostalCode(), postal) || !Objects.equals(a.getCountryCode(), r.countryCode());
        a.setLine1(r.line1().trim());
        a.setLine2(line2);
        a.setCity(r.city().trim());
        a.setSubdivision(subdivision);
        a.setPostalCode(postal);
        a.setCountryCode(r.countryCode());
        a.setLatitude(r.latitude());
        a.setLongitude(r.longitude());
        if (a.getValidationStatus() == null || (moved && a.getLifecycleStatus() != Lifecycle.ACTIVE)) {
            a.setValidationStatus(ValidationStatus.UNVERIFIED);   // a corrected (or new) address waits for validation again
        }
    }

    @Override
    protected void describe(CustomerAddress a, Map<String, Object> v) {
        v.put("customerCode", refs.customerCode(a.getCustomerId()));
        v.put("addressCode", a.getAddressCode());
        v.put("line1", a.getLine1());
        v.put("line2", a.getLine2());
        v.put("city", a.getCity());
        v.put("subdivision", a.getSubdivision());
        v.put("postalCode", a.getPostalCode());
        v.put("countryCode", a.getCountryCode());
        v.put("latitude", Rules.num(a.getLatitude()));
        v.put("longitude", Rules.num(a.getLongitude()));
        v.put("validationStatus", a.getValidationStatus() == null ? null : a.getValidationStatus().name());
    }

    @Override
    public List<GovernedEntity> parents(CustomerAddress a) {
        return List.of(refs.customerById(a.getCustomerId()));
    }

    @Override
    public void onActivated(CustomerAddress a, String who, Instant now, String comment, boolean reactivation) {
        a.setValidationStatus(ValidationStatus.VALID);
    }

    @Override
    public void onRejected(CustomerAddress a, String who, Instant now, String comment) {
        a.setValidationStatus(ValidationStatus.INVALID);
    }

    @Override
    public long activeDependents(CustomerAddress a) {
        return accountAddresses.findByTenantIdAndAddressId(a.getTenantId(), a.getId()).stream()
                .filter(x -> x.getLifecycleStatus() == Lifecycle.ACTIVE).count();
    }

    @Override
    public Set<String> redactedFields() {
        return Set.of("line1", "line2", "latitude", "longitude");
    }

    @Override
    public String summary(CustomerAddress a) {
        return refs.customerCode(a.getCustomerId()) + "/" + a.getAddressCode() + ", " + a.getCity() + " " + a.getCountryCode();
    }

    /** Used by erasure: the coordinates and street of a person are removed, the city and country stay for tax records. */
    static void erase(CustomerAddress a) {
        a.setLine1("[erased]");
        a.setLine2(null);
        a.setLatitude((BigDecimal) null);
        a.setLongitude((BigDecimal) null);
    }
}
