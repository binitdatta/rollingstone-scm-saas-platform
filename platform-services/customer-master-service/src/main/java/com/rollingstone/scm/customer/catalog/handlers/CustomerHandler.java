package com.rollingstone.scm.customer.catalog.handlers;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.catalog.TypeHandler;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerAccount;
import com.rollingstone.scm.customer.model.CustomerAddress;
import com.rollingstone.scm.customer.model.CustomerGroup;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.customer.remote.OwnerServices;
import com.rollingstone.scm.customer.remote.OwnerServices.Ref;

/**
 * A customer: a PERSON, a BUSINESS or a GOVERNMENT body, addressed by its code. Businesses and public bodies need their
 * legal name (invoices and tax exemptions are issued to it). It becomes ACTIVE once it has an address; its commercial
 * status (customerStatus) follows its life cycle and its holds - see {@link CustomerStatus}. Names are personal data
 * for a PERSON, so display and legal name are redacted in history and events for every customer.
 */
@Component
public class CustomerHandler extends TypeHandler<Customer, Requests.CustomerRequest> {

    private final Customer.Repository repository;
    private final CustomerRefs refs;
    private final CustomerAccount.Repository accounts;
    private final CustomerAddress.Repository addresses;
    private final OwnerServices owners;
    private final CustomerStatus status;

    public CustomerHandler(Customer.Repository repository, CustomerRefs refs, CustomerAccount.Repository accounts,
                           CustomerAddress.Repository addresses, OwnerServices owners, @Lazy CustomerStatus status) {
        this.repository = repository;
        this.refs = refs;
        this.accounts = accounts;
        this.addresses = addresses;
        this.owners = owners;
        this.status = status;
    }

    @Override public MasterType type() { return MasterType.CUSTOMER; }
    @Override public Class<Requests.CustomerRequest> requestType() { return Requests.CustomerRequest.class; }
    @Override public Customer.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("code", "Code", true, "Upper-case letters, digits, '.', '_' or '-'. Cannot change later.").fixed(),
                FieldSpec.options("customerType", "Customer type", List.of("PERSON", "BUSINESS", "GOVERNMENT"), null).fixed(),
                FieldSpec.text("displayName", "Display name", true, "How the customer is shown and addressed"),
                FieldSpec.text("legalName", "Legal name", false, "Required for BUSINESS and GOVERNMENT: invoices go to it").locked(),
                FieldSpec.ref("groupCode", "Customer group", MasterType.CUSTOMER_GROUP, null).optional(),
                FieldSpec.text("externalPartyRef", "External party id", false, "Id in the CRM or ERP, e.g. SF-0015000000XYZ"),
                FieldSpec.text("defaultCurrency", "Default currency", true, "ISO 4217, checked with reference data"));
    }

    @Override
    public Customer create(String tenantId, Requests.CustomerRequest r) {
        if (r.code() == null || r.code().isBlank()) {
            throw new ApiException.BadRequest("CODE_REQUIRED", "code is required when creating a Customer");
        }
        if (repository.existsByTenantIdAndCode(tenantId, r.code())) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "Customer '" + r.code() + "' already exists");
        }
        Customer c = new Customer(tenantId, r.code());
        c.setStatus(Customer.Status.PENDING);
        fill(c, r);
        return c;
    }

    @Override
    public void apply(Customer c, Requests.CustomerRequest r) {
        if (r.code() != null && !r.code().equals(c.getCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a Customer can never change");
        }
        fill(c, r);
    }

    private void fill(Customer c, Requests.CustomerRequest r) {
        Customer.CustomerType type = Rules.oneOf(r.customerType(), Customer.CustomerType.class, "customerType");
        String legal = r.legalName() == null || r.legalName().isBlank() ? null : r.legalName().trim();
        if (type != Customer.CustomerType.PERSON && legal == null) {
            throw new ApiException.BusinessRule("LEGAL_NAME_REQUIRED", "A " + type + " customer needs its legal name"
                    + " (as registered): invoices, contracts and tax exemptions are issued to it");
        }
        CustomerGroup group = refs.groupOrNull(c.getTenantId(), r.groupCode());
        if (!r.defaultCurrency().equals(c.getDefaultCurrency())) {
            owners.requireActive(c.getTenantId(), List.of(Ref.currency(r.defaultCurrency(), "defaultCurrency")));
        }
        c.setCustomerType(type);
        c.setDisplayName(r.displayName().trim());
        c.setLegalName(legal);
        c.setGroupId(group == null ? null : group.getId());
        c.setExternalPartyRef(r.externalPartyRef() == null || r.externalPartyRef().isBlank() ? null : r.externalPartyRef().trim());
        c.setDefaultCurrency(r.defaultCurrency());
    }

    @Override
    protected void describe(Customer c, Map<String, Object> v) {
        v.put("code", c.getCode());
        v.put("customerType", c.getCustomerType().name());
        v.put("displayName", c.getDisplayName());
        v.put("legalName", c.getLegalName());
        v.put("groupCode", refs.groupCode(c.getGroupId()));
        v.put("externalPartyRef", c.getExternalPartyRef());
        v.put("defaultCurrency", c.getDefaultCurrency());
        v.put("customerStatus", c.getStatus() == null ? null : c.getStatus().name());
    }

    @Override
    public Optional<Customer> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<Customer> search(String tenantId, Lifecycle lifecycle, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, lifecycle, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("code")));
    }

    @Override
    public String key(Customer c) {
        return c.getCode();
    }

    @Override
    public String summary(Customer c) {
        return c.getCode() + " - " + c.getDisplayName();
    }

    @Override
    public List<GovernedEntity> parents(Customer c) {
        return c.getGroupId() == null ? List.of() : List.of(refs.groupById(c.getGroupId()));
    }

    @Override
    public void readyToActivate(Customer c) {
        boolean address = addresses.findByTenantIdAndCustomerId(c.getTenantId(), c.getId()).stream()
                .anyMatch(a -> Rules.PENDING_OR_ACTIVE.contains(a.getLifecycleStatus()));
        if (!address) {
            throw new ApiException.BusinessRule("CUSTOMER_NOT_READY", "Customer " + c.getCode() + " cannot become ACTIVE yet: it needs"
                    + " an address (DRAFT is enough; addresses are validated after the customer)");
        }
    }

    @Override
    public void onActivated(Customer c, String who, Instant now, String comment, boolean reactivation) {
        c.setStatus(status.expected(c));
    }

    @Override
    public void onDeactivated(Customer c, String who, Instant now) {
        c.setStatus(Customer.Status.CLOSED);
    }

    @Override
    public long activeDependents(Customer c) {
        return accounts.findByTenantIdAndCustomerId(c.getTenantId(), c.getId()).stream()
                .filter(a -> a.getLifecycleStatus() == Lifecycle.ACTIVE).count();
    }

    @Override
    public Set<String> redactedFields() {
        return Set.of("displayName", "legalName");
    }

    /** For callers that build lists of customers' accounts. */
    public List<CustomerAccount> accounts(Customer c) {
        return new ArrayList<>(accounts.findByTenantIdAndCustomerId(c.getTenantId(), c.getId()));
    }
}
