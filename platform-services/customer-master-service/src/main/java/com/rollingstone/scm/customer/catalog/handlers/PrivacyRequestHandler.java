package com.rollingstone.scm.customer.catalog.handlers;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.catalog.TypeHandler;
import com.rollingstone.scm.customer.change.BusinessAudit;
import com.rollingstone.scm.customer.change.ChangeRecorder;
import com.rollingstone.scm.customer.change.MasterDataService;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerAddress;
import com.rollingstone.scm.customer.model.CustomerContact;
import com.rollingstone.scm.customer.model.CustomerPrivacyRequest;
import com.rollingstone.scm.customer.model.CustomerPrivacyRequest.RequestStatus;
import com.rollingstone.scm.customer.model.CustomerPrivacyRequest.RequestType;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;

/**
 * A data subject request (GDPR / CCPA): ACCESS, CORRECTION, ERASURE or RESTRICTION, due 30 days after it was
 * received unless a due date up to 90 days is given. It is OPEN while a DRAFT; approving it means it was carried out
 * (COMPLETED, completedAt); rejecting it (with the reason) makes it REJECTED, and editing a rejected request sends it
 * back for REVIEW. Completing an ERASURE erases the customer's personal data here: every contact (name, e-mail, phone;
 * the contact is archived), and for a PERSON also the display and legal name and the street lines and coordinates of
 * the addresses. City, country, accounts, consents and history stay: they are kept for tax and legal reasons. Each
 * record changed records PersonalDataErased. Requests of a closed (INACTIVE) customer are handled too.
 */
@Component
public class PrivacyRequestHandler extends DetailHandler<CustomerPrivacyRequest, Requests.PrivacyRequestRequest> {

    private final CustomerPrivacyRequest.Repository repository;
    private final Customer.Repository customers;
    private final CustomerContact.Repository contacts;
    private final CustomerAddress.Repository addresses;
    private final CustomerRefs refs;
    private final Clock clock;
    private final ChangeRecorder recorder;
    private final CustomerHandler customerHandler;
    private final CustomerContactHandler contactHandler;
    private final CustomerAddressHandler addressHandler;

    public PrivacyRequestHandler(Lookups lookups, CustomerPrivacyRequest.Repository repository, Customer.Repository customers,
                                 CustomerContact.Repository contacts, CustomerAddress.Repository addresses, CustomerRefs refs, Clock clock,
                                 ChangeRecorder recorder, @Lazy CustomerHandler customerHandler, @Lazy CustomerContactHandler contactHandler,
                                 @Lazy CustomerAddressHandler addressHandler) {
        super(lookups);
        this.repository = repository;
        this.customers = customers;
        this.contacts = contacts;
        this.addresses = addresses;
        this.refs = refs;
        this.clock = clock;
        this.recorder = recorder;
        this.customerHandler = customerHandler;
        this.contactHandler = contactHandler;
        this.addressHandler = addressHandler;
    }

    @Override public MasterType type() { return MasterType.PRIVACY_REQUEST; }
    @Override public Class<Requests.PrivacyRequestRequest> requestType() { return Requests.PrivacyRequestRequest.class; }
    @Override public CustomerPrivacyRequest.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("customerCode", "Customer", MasterType.CUSTOMER, null).fixed(),
                FieldSpec.text("requestCode", "Request code", true, "e.g. DSR-2026-0042").fixed(),
                FieldSpec.options("requestType", "Request", List.of("ACCESS", "CORRECTION", "ERASURE", "RESTRICTION"), null).locked(),
                FieldSpec.text("receivedAt", "Received at", false, "ISO instant; empty = now").locked(),
                FieldSpec.text("dueAt", "Due at", false, "Empty = received + 30 days; at most + 90 days").locked());
    }

    @Override
    public CustomerPrivacyRequest create(String tenantId, Requests.PrivacyRequestRequest r) {
        Customer c = refs.customer(tenantId, r.customerCode());
        String code = r.requestCode().trim().toUpperCase(Locale.ROOT);
        repository.findByTenantIdAndRequestCode(tenantId, code).ifPresent(o -> {
            throw new ApiException.Conflict("REQUEST_CODE_EXISTS", "Privacy request " + code + " already exists (#" + o.getId() + ")");
        });
        CustomerPrivacyRequest p = new CustomerPrivacyRequest(tenantId);
        p.setCustomerId(c.getId());
        p.setRequestCode(code);
        p.setRequestStatus(RequestStatus.OPEN);
        fill(p, r);
        return p;
    }

    @Override
    public void apply(CustomerPrivacyRequest p, Requests.PrivacyRequestRequest r) {
        if (p.getRequestStatus() == RequestStatus.COMPLETED) {
            throw new ApiException.BusinessRule("REQUEST_COMPLETED", "Privacy request " + p.getRequestCode() + " was completed on "
                    + p.getCompletedAt() + " and is a record now");
        }
        fill(p, r);
        if (p.getRequestStatus() == RequestStatus.REJECTED) {
            p.setRequestStatus(RequestStatus.REVIEW);
        }
    }

    private void fill(CustomerPrivacyRequest p, Requests.PrivacyRequestRequest r) {
        Instant received = r.receivedAt() == null ? (p.getReceivedAt() == null ? clock.instant() : p.getReceivedAt()) : r.receivedAt();
        if (received.isAfter(clock.instant().plusSeconds(60))) {
            throw new ApiException.BusinessRule("RECEIVED_IN_FUTURE", "receivedAt (" + received + ") is in the future");
        }
        p.setRequestType(Rules.oneOf(r.requestType(), RequestType.class, "requestType"));
        p.setReceivedAt(received);
        p.setDueAt(Rules.privacyDueAt(received, r.dueAt()));
    }

    @Override
    protected void describe(CustomerPrivacyRequest p, Map<String, Object> v) {
        v.put("customerCode", refs.customerCode(p.getCustomerId()));
        v.put("requestCode", p.getRequestCode());
        v.put("requestType", p.getRequestType().name());
        v.put("requestStatus", p.getRequestStatus().name());
        v.put("receivedAt", p.getReceivedAt());
        v.put("dueAt", p.getDueAt());
        v.put("completedAt", p.getCompletedAt());
    }

    @Override
    public void onActivated(CustomerPrivacyRequest p, String who, Instant now, String comment, boolean reactivation) {
        if (reactivation) {
            throw new ApiException.BusinessRule("REQUEST_COMPLETED", "Privacy request " + p.getRequestCode() + " was already completed");
        }
        p.setRequestStatus(RequestStatus.COMPLETED);
        p.setCompletedAt(now);
        if (p.getRequestType() == RequestType.ERASURE) {
            erase(p, who, now);
        }
    }

    @Override
    public void onRejected(CustomerPrivacyRequest p, String who, Instant now, String comment) {
        p.setRequestStatus(RequestStatus.REJECTED);
    }

    private void erase(CustomerPrivacyRequest p, String who, Instant now) {
        String why = "privacy request " + p.getRequestCode() + " (ERASURE)";
        Customer c = refs.customerById(p.getCustomerId());
        for (CustomerContact contact : contacts.findByTenantIdAndCustomerId(c.getTenantId(), c.getId())) {
            Map<String, Object> before = contactHandler.view(contact);
            CustomerContactHandler.erase(contact);
            if (contact.getLifecycleStatus() != Lifecycle.ARCHIVED) {
                contact.changeStatus(Lifecycle.ARCHIVED, now);
            }
            contact.touch(who, now);
            contacts.saveAndFlush(contact);
            record(MasterType.CUSTOMER_CONTACT, contactHandler, contact, String.valueOf(contact.getId()), before, why);
        }
        if (c.getCustomerType() != Customer.CustomerType.PERSON) {
            return;   // a company's name and addresses are not personal data
        }
        for (CustomerAddress a : addresses.findByTenantIdAndCustomerId(c.getTenantId(), c.getId())) {
            Map<String, Object> before = addressHandler.view(a);
            CustomerAddressHandler.erase(a);
            a.touch(who, now);
            addresses.saveAndFlush(a);
            record(MasterType.CUSTOMER_ADDRESS, addressHandler, a, String.valueOf(a.getId()), before, why);
        }
        Map<String, Object> before = customerHandler.view(c);
        c.setDisplayName("[erased] " + c.getCode());
        c.setLegalName(null);
        c.setExternalPartyRef(null);
        c.touch(who, now);
        customers.saveAndFlush(c);
        record(MasterType.CUSTOMER, customerHandler, c, c.getCode(), before, why);
    }

    private <E extends GovernedEntity> void record(MasterType type, TypeHandler<E, ?> h, E e, String key, Map<String, Object> before, String why) {
        Map<String, Object> after = h.view(e);
        Map<String, Object> changes = new LinkedHashMap<>();
        after.forEach((k, v) -> {
            if (!TypeHandler.META.contains(k) && !Objects.equals(before.get(k), v)) {
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("from", before.get(k));
                c.put("to", v);
                changes.put(k, c);
            }
        });
        if (!Objects.equals(before.get("status"), after.get("status"))) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("from", before.get("status"));
            c.put("to", after.get("status"));
            changes.put("status", c);
        }
        recorder.record(type, e, key, BusinessAudit.Operation.UPDATE, "PersonalDataErased", MasterDataService.redact(h, changes), why,
                MasterDataService.redact(h, after));
    }

    @Override
    public String summary(CustomerPrivacyRequest p) {
        return p.getRequestCode() + " " + p.getRequestType() + " (" + refs.customerCode(p.getCustomerId()) + ", " + p.getRequestStatus() + ")";
    }
}
