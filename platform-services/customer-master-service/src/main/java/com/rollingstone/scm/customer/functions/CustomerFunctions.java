package com.rollingstone.scm.customer.functions;

import java.time.Clock;
import java.time.LocalTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.customer.catalog.HandlerRegistry;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.TypeHandler;
import com.rollingstone.scm.customer.catalog.handlers.CustomerAccountHandler;
import com.rollingstone.scm.customer.catalog.handlers.Rules;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.*;
import com.rollingstone.scm.customer.model.AccountAddress.AddressRole;
import com.rollingstone.scm.customer.model.CustomerAccount.CreditStatus;
import com.rollingstone.scm.customer.model.CustomerPrivacyRequest.RequestStatus;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.customer.remote.OwnerServices;
import com.rollingstone.scm.customer.remote.OwnerServices.Ref;
import com.rollingstone.scm.customer.tenant.TenantContext;

/**
 * Read models other services and the UI ask for: a customer's whole profile, whether an account may place an order
 * now (and why not), when an order placed now would be delivered to a ship-to, which of our items a customer's own item
 * code means, whether a customer consents to a purpose, and which privacy requests are due.
 */
@Service
@Transactional(readOnly = true)
public class CustomerFunctions {

    /** How far ahead a delivery promise looks for a delivery window. */
    static final int PROMISE_HORIZON_DAYS = 28;

    private final TenantContext tenants;
    private final HandlerRegistry handlers;
    private final Customer.Repository customers;
    private final CustomerGroup.Repository groups;
    private final CustomerAccount.Repository accounts;
    private final CustomerAddress.Repository addresses;
    private final CustomerContact.Repository contacts;
    private final AccountAddress.Repository accountAddresses;
    private final CustomerChannel.Repository channels;
    private final CustomerServiceProfile.Repository serviceProfiles;
    private final CustomerDeliveryWindow.Repository windows;
    private final CustomerShippingPreference.Repository shipping;
    private final CustomerTaxProfile.Repository taxProfiles;
    private final CustomerCreditReview.Repository creditReviews;
    private final CustomerConsent.Repository consents;
    private final CustomerPrivacyRequest.Repository privacyRequests;
    private final CustomerReturnPolicy.Repository returnPolicies;
    private final CustomerHold.Repository holds;
    private final CustomerRelationship.Repository relationships;
    private final CustomerItemReference.Repository itemReferences;
    private final CustomerDocument.Repository documents;
    private final OwnerServices owners;
    private final Clock clock;

    public CustomerFunctions(TenantContext tenants, HandlerRegistry handlers, Customer.Repository customers, CustomerGroup.Repository groups,
                             CustomerAccount.Repository accounts, CustomerAddress.Repository addresses, CustomerContact.Repository contacts,
                             AccountAddress.Repository accountAddresses, CustomerChannel.Repository channels,
                             CustomerServiceProfile.Repository serviceProfiles, CustomerDeliveryWindow.Repository windows,
                             CustomerShippingPreference.Repository shipping, CustomerTaxProfile.Repository taxProfiles,
                             CustomerCreditReview.Repository creditReviews, CustomerConsent.Repository consents,
                             CustomerPrivacyRequest.Repository privacyRequests, CustomerReturnPolicy.Repository returnPolicies,
                             CustomerHold.Repository holds, CustomerRelationship.Repository relationships,
                             CustomerItemReference.Repository itemReferences, CustomerDocument.Repository documents, OwnerServices owners,
                             Clock clock) {
        this.tenants = tenants;
        this.handlers = handlers;
        this.customers = customers;
        this.groups = groups;
        this.accounts = accounts;
        this.addresses = addresses;
        this.contacts = contacts;
        this.accountAddresses = accountAddresses;
        this.channels = channels;
        this.serviceProfiles = serviceProfiles;
        this.windows = windows;
        this.shipping = shipping;
        this.taxProfiles = taxProfiles;
        this.creditReviews = creditReviews;
        this.consents = consents;
        this.privacyRequests = privacyRequests;
        this.returnPolicies = returnPolicies;
        this.holds = holds;
        this.relationships = relationships;
        this.itemReferences = itemReferences;
        this.documents = documents;
        this.owners = owners;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ profile

    public Map<String, Object> profile(String tenant, String code) {
        String t = tenants.read(tenant).tenantId();
        Customer c = customer(t, code);
        LocalDate today = LocalDate.now(clock);
        Map<String, Object> p = new LinkedHashMap<>(view(MasterType.CUSTOMER, c));
        p.put("groupName", c.getGroupId() == null ? null : groups.findById(c.getGroupId()).map(CustomerGroup::getName).orElse(null));
        p.put("addresses", live(addresses.findByTenantIdAndCustomerId(t, c.getId()), MasterType.CUSTOMER_ADDRESS));
        p.put("contacts", live(contacts.findByTenantIdAndCustomerId(t, c.getId()), MasterType.CUSTOMER_CONTACT));
        p.put("channels", channels.findByTenantIdAndCustomerId(t, c.getId()).stream().filter(Rules::live).map(ch -> {
            Map<String, Object> v = view(MasterType.CUSTOMER_CHANNEL, ch);
            v.put("currentToday", ch.isActive() && Rules.covers(ch.getValidFrom(), ch.getValidTo(), today));
            return v;
        }).toList());
        p.put("documents", documents.findByTenantIdAndCustomerId(t, c.getId()).stream().filter(Rules::live).map(d -> {
            Map<String, Object> v = view(MasterType.CUSTOMER_DOCUMENT, d);
            v.put("expired", d.getExpiresOn() != null && d.getExpiresOn().isBefore(today));
            v.put("daysLeft", d.getExpiresOn() == null ? null : ChronoUnit.DAYS.between(today, d.getExpiresOn()));
            return v;
        }).toList());
        p.put("parents", live(relationships.findByTenantIdAndChildCustomerId(t, c.getId()), MasterType.CUSTOMER_RELATIONSHIP));
        p.put("children", live(relationships.findByTenantIdAndParentCustomerId(t, c.getId()), MasterType.CUSTOMER_RELATIONSHIP));
        p.put("consents", currentConsents(t, c));
        p.put("privacyRequests", privacyRequests.findByTenantIdAndCustomerId(t, c.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(CustomerPrivacyRequest::getReceivedAt).reversed())
                .map(x -> view(MasterType.PRIVACY_REQUEST, x)).toList());

        List<CustomerAccount> accs = accounts.findByTenantIdAndCustomerId(t, c.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(CustomerAccount::getAccountNumber)).toList();
        Map<String, String> names = owners.names(t, accs.stream().map(a -> Ref.legalEntity(a.getOrganizationRef(), "sellingEntityCode")).toList());
        List<Map<String, Object>> accountViews = new ArrayList<>();
        for (CustomerAccount a : accs) {
            Map<String, Object> v = view(MasterType.CUSTOMER_ACCOUNT, a);
            v.put("sellingEntityName", names.get("LEGAL_ENTITY:" + a.getOrganizationRef()));
            v.put("addresses", live(accountAddresses.findByTenantIdAndAccountId(t, a.getId()), MasterType.ACCOUNT_ADDRESS));
            v.put("deliveryWindows", windows.findByTenantIdAndAccountId(t, a.getId()).stream().filter(Rules::live)
                    .sorted(Comparator.comparing(CustomerDeliveryWindow::getWeekday).thenComparing(CustomerDeliveryWindow::getStartLocal))
                    .map(w -> view(MasterType.DELIVERY_WINDOW, w)).toList());
            v.put("serviceProfiles", periods(serviceProfiles.findByTenantIdAndAccountId(t, a.getId()), MasterType.SERVICE_PROFILE, today,
                    CustomerServiceProfile::getValidFrom, CustomerServiceProfile::getValidTo));
            v.put("shippingPreference", shipping.findByTenantIdAndAccountId(t, a.getId()).stream().filter(Rules::live).findFirst()
                    .map(x -> view(MasterType.SHIPPING_PREFERENCE, x)).orElse(null));
            v.put("taxProfiles", periods(taxProfiles.findByTenantIdAndAccountId(t, a.getId()), MasterType.TAX_PROFILE, today,
                    CustomerTaxProfile::getValidFrom, CustomerTaxProfile::getValidTo));
            v.put("returnPolicies", periods(returnPolicies.findByTenantIdAndAccountId(t, a.getId()), MasterType.RETURN_POLICY, today,
                    CustomerReturnPolicy::getValidFrom, CustomerReturnPolicy::getValidTo));
            v.put("creditReviews", creditReviews.findByTenantIdAndAccountId(t, a.getId()).stream().filter(Rules::live)
                    .sorted(Comparator.comparing(CustomerCreditReview::getReviewedAt).reversed())
                    .map(x -> view(MasterType.CREDIT_REVIEW, x)).toList());
            v.put("holds", holds.findByTenantIdAndAccountId(t, a.getId()).stream().filter(Rules::live)
                    .sorted(Comparator.comparing(CustomerHold::getPlacedAt).reversed())
                    .map(x -> view(MasterType.CUSTOMER_HOLD, x)).toList());
            v.put("itemReferences", live(itemReferences.findByTenantIdAndAccountId(t, a.getId()), MasterType.ITEM_REFERENCE));
            v.put("orderReadiness", readiness(c, a, null));
            accountViews.add(v);
        }
        p.put("accounts", accountViews);
        return p;
    }

    // ------------------------------------------------------------------ order readiness

    /** Whether the account may place an order now (to the given ship-to, or its default one), and every reason why not. */
    public Map<String, Object> orderReadiness(String tenant, String accountNumber, String shipTo) {
        String t = tenants.read(tenant).tenantId();
        CustomerAccount a = account(t, accountNumber);
        return readiness(customers.findById(a.getCustomerId()).orElseThrow(), a, shipTo);
    }

    /** The return terms agreed with this account that are in force today; policyCode null when nothing is agreed. */
    public Map<String, Object> returnTerms(String tenant, String accountNumber) {
        String t = tenants.read(tenant).tenantId();
        CustomerAccount a = account(t, accountNumber);
        LocalDate today = LocalDate.now(clock);
        CustomerReturnPolicy p = returnPolicies.findByTenantIdAndAccountId(t, a.getId()).stream()
                .filter(x -> x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), today)).findFirst().orElse(null);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("accountNumber", a.getAccountNumber());
        v.put("policyCode", p == null ? null : p.getPolicyCode());
        v.put("returnDays", p == null ? null : p.getReturnDays());
        v.put("authorizationRequired", p == null ? null : p.isAuthorizationRequired());
        v.put("validTo", p == null ? null : p.getValidTo());
        return v;
    }

    private Map<String, Object> readiness(Customer c, CustomerAccount a, String shipTo) {
        String t = c.getTenantId();
        LocalDate today = LocalDate.now(clock);
        List<Map<String, String>> blockers = new ArrayList<>();
        List<Map<String, String>> warnings = new ArrayList<>();
        if (!c.isActive()) {
            blockers.add(reason("CUSTOMER_NOT_ACTIVE", "Customer " + c.getCode() + " is " + c.getLifecycleStatus()));
        } else if (c.getStatus() == Customer.Status.BLOCKED) {
            blockers.add(reason("CUSTOMER_BLOCKED", "Customer " + c.getCode() + " is BLOCKED by a FRAUD or COMPLIANCE hold"));
        }
        if (!a.isActive()) {
            blockers.add(reason("ACCOUNT_NOT_ACTIVE", "Account " + a.getAccountNumber() + " is " + a.getLifecycleStatus()));
        }
        List<CustomerHold> placed = holds.findByTenantIdAndAccountId(t, a.getId()).stream().filter(GovernedEntity::isActive).toList();
        placed.forEach(h -> blockers.add(reason("ON_HOLD", h.getHoldType() + " hold #" + h.getId() + " (" + h.getReasonCode()
                + ") placed " + h.getPlacedAt())));
        boolean prepaid = CustomerAccountHandler.PREPAID.contains(a.getAccountType());
        if (!prepaid && a.getCreditStatus() != CreditStatus.APPROVED) {
            blockers.add(reason("CREDIT_NOT_APPROVED", "Credit of account " + a.getAccountNumber() + " is " + a.getCreditStatus()
                    + "; a credit review must be approved first"));
        }

        List<AccountAddress> links = accountAddresses.findByTenantIdAndAccountId(t, a.getId()).stream().filter(GovernedEntity::isActive).toList();
        Optional<AccountAddress> ship = pick(links, AddressRole.SHIP_TO, shipTo, c);
        if (ship.isEmpty()) {
            blockers.add(reason("NO_SHIP_TO", shipTo == null ? "Account " + a.getAccountNumber() + " has no ACTIVE default SHIP_TO address"
                    : shipTo.toUpperCase(Locale.ROOT) + " is not an ACTIVE SHIP_TO of account " + a.getAccountNumber()));
        }
        Optional<AccountAddress> bill = pick(links, AddressRole.BILL_TO, null, c);
        if (bill.isEmpty()) {
            (prepaid ? warnings : blockers).add(reason("NO_BILL_TO", "Account " + a.getAccountNumber() + " has no ACTIVE default BILL_TO address"
                    + (prepaid ? " (paid up front; the invoice goes to the ship-to)" : "")));
        }
        CustomerAddress shipAddress = ship.map(x -> addresses.findById(x.getAddressId()).orElseThrow()).orElse(null);
        Optional<CustomerTaxProfile> tax = Optional.empty();
        if (shipAddress != null) {
            tax = taxProfiles.findByTenantIdAndAccountId(t, a.getId()).stream()
                    .filter(x -> x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), today)
                            && (x.getJurisdictionCode().equals(shipAddress.getSubdivision()) || x.getJurisdictionCode().equals(shipAddress.getCountryCode())))
                    .max(Comparator.comparing(x -> x.getJurisdictionCode().length()));   // a subdivision profile wins over the country's
            if (tax.isEmpty()) {
                warnings.add(reason("NO_TAX_PROFILE", "No tax profile in force for " + (shipAddress.getSubdivision() == null
                        ? shipAddress.getCountryCode() : shipAddress.getSubdivision()) + "; the tax engine applies its default"));
            }
        }
        Optional<CustomerServiceProfile> service = serviceProfiles.findByTenantIdAndAccountId(t, a.getId()).stream()
                .filter(x -> x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), today)).findFirst();
        if (service.isEmpty()) {
            warnings.add(reason("NO_SERVICE_PROFILE", "No service profile in force today; order promising uses the standard lead time"));
        }

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("accountNumber", a.getAccountNumber());
        r.put("customerCode", c.getCode());
        r.put("ready", blockers.isEmpty());
        r.put("blockers", blockers);
        r.put("warnings", warnings);
        Map<String, Object> credit = new LinkedHashMap<>();
        credit.put("applies", !prepaid);
        credit.put("status", a.getCreditStatus().name());
        credit.put("limit", Rules.num(a.getCreditLimit()));
        credit.put("currencyCode", a.getCurrencyCode());
        credit.put("paymentTermCode", a.getPaymentTermRef());
        r.put("credit", credit);
        r.put("shipTo", shipAddress == null ? null : addressSummary(shipAddress));
        r.put("billTo", bill.map(x -> addressSummary(addresses.findById(x.getAddressId()).orElseThrow())).orElse(null));
        r.put("taxProfile", tax.map(x -> view(MasterType.TAX_PROFILE, x)).orElse(null));
        r.put("serviceProfile", service.map(x -> view(MasterType.SERVICE_PROFILE, x)).orElse(null));
        r.put("shippingPreference", shipping.findByTenantIdAndAccountId(t, a.getId()).stream().filter(GovernedEntity::isActive).findFirst()
                .map(x -> view(MasterType.SHIPPING_PREFERENCE, x)).orElse(null));
        return r;
    }

    /** The named address in that role, or else the role's default. Only ACTIVE links to VALID (ACTIVE) addresses count. */
    private Optional<AccountAddress> pick(List<AccountAddress> links, AddressRole role, String addressCode, Customer c) {
        return links.stream().filter(x -> x.getAddressRole() == role)
                .filter(x -> addresses.findById(x.getAddressId()).map(GovernedEntity::isActive).orElse(false))
                .filter(x -> addressCode == null ? Boolean.TRUE.equals(x.isDefault())
                        : addresses.findById(x.getAddressId()).map(ad -> ad.getAddressCode().equalsIgnoreCase(addressCode.trim())).orElse(false))
                .findFirst();
    }

    // ------------------------------------------------------------------ delivery promise

    /**
     * When an order placed at {@code from} (default now) would arrive at a ship-to: the service profile's delivery days
     * are counted in working days (Monday to Friday) in the ship-to's time zone, then the first delivery window on or
     * after that day is taken. Without windows the ship-to receives any time on that day.
     */
    public Map<String, Object> deliveryPromise(String tenant, String accountNumber, String shipTo, Instant from) {
        String t = tenants.read(tenant).tenantId();
        CustomerAccount a = account(t, accountNumber);
        Customer c = customers.findById(a.getCustomerId()).orElseThrow();
        List<AccountAddress> links = accountAddresses.findByTenantIdAndAccountId(t, a.getId()).stream().filter(GovernedEntity::isActive).toList();
        AccountAddress link = pick(links, AddressRole.SHIP_TO, shipTo, c).orElseThrow(() -> new ApiException.BusinessRule("NO_SHIP_TO",
                shipTo == null ? "Account " + a.getAccountNumber() + " has no ACTIVE default SHIP_TO address"
                        : shipTo.toUpperCase(Locale.ROOT) + " is not an ACTIVE SHIP_TO of account " + a.getAccountNumber()));
        CustomerAddress address = addresses.findById(link.getAddressId()).orElseThrow();
        Instant orderedAt = from == null ? clock.instant() : from;
        LocalDate orderDay = orderedAt.atZone(java.time.ZoneOffset.UTC).toLocalDate();
        Optional<CustomerServiceProfile> service = serviceProfiles.findByTenantIdAndAccountId(t, a.getId()).stream()
                .filter(x -> x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), orderDay)).findFirst();
        int days = service.map(CustomerServiceProfile::getDeliveryDays).orElse(5);
        List<CustomerDeliveryWindow> ws = windows.findByTenantIdAndAccountIdAndAddressId(t, a.getId(), address.getId()).stream()
                .filter(GovernedEntity::isActive)
                .sorted(Comparator.comparing(CustomerDeliveryWindow::getWeekday).thenComparing(CustomerDeliveryWindow::getStartLocal)).toList();
        ZoneId zone = ws.isEmpty() ? java.time.ZoneOffset.UTC : ZoneId.of(ws.getFirst().getTimeZone());
        ZonedDateTime orderedLocal = orderedAt.atZone(zone);
        LocalDate earliest = Promise.addWorkingDays(orderedLocal.toLocalDate(), days);

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("accountNumber", a.getAccountNumber());
        r.put("shipTo", addressSummary(address));
        r.put("orderedAt", orderedAt);
        r.put("timeZone", zone.getId());
        r.put("serviceProfile", service.map(CustomerServiceProfile::getProfileCode).orElse(null));
        r.put("deliveryDays", days);
        r.put("standardLeadTimeUsed", service.isEmpty());
        r.put("earliestDate", earliest);
        LocalTime notBefore = earliest.equals(orderedLocal.toLocalDate()) ? orderedLocal.toLocalTime() : null;
        Optional<Promise.Slot> slot = Promise.firstWindow(earliest, notBefore, ws.stream()
                .map(w -> new Promise.Window(w.getWeekday(), w.getStartLocal(), w.getEndLocal())).toList(), PROMISE_HORIZON_DAYS);
        if (ws.isEmpty()) {
            r.put("deliveryDate", earliest);
            r.put("window", null);
            r.put("note", "No delivery windows: the ship-to receives any time");
        } else if (slot.isEmpty()) {
            throw new ApiException.BusinessRule("NO_DELIVERY_WINDOW", "No delivery window within " + PROMISE_HORIZON_DAYS + " days of " + earliest);
        } else {
            Promise.Slot s = slot.get();
            ZonedDateTime start = s.date().atTime(s.start()).atZone(zone);
            ZonedDateTime end = s.date().atTime(s.end()).atZone(zone);
            r.put("deliveryDate", s.date());
            Map<String, Object> w = new LinkedHashMap<>();
            w.put("day", s.date().getDayOfWeek().name());
            w.put("startLocal", s.start().toString());
            w.put("endLocal", s.end().toString());
            w.put("startUtc", start.toInstant());
            w.put("endUtc", end.toInstant());
            w.put("utcOffset", start.getOffset().getId());
            r.put("window", w);
        }
        service.ifPresent(x -> {
            r.put("partialShipAllowed", x.isPartialShipAllowed());
            r.put("signatureRequired", x.isSignatureRequired());
        });
        shipping.findByTenantIdAndAccountId(t, a.getId()).stream().filter(GovernedEntity::isActive).findFirst().ifPresent(x -> {
            r.put("carrierCode", x.getCarrierRef());
            r.put("serviceCode", x.getServiceRef());
            r.put("shipComplete", x.isShipComplete());
            r.put("shippingInstruction", x.getShippingInstruction());
        });
        return r;
    }

    // ------------------------------------------------------------------ customer item code -> our item

    public Map<String, Object> item(String tenant, String accountNumber, String customerItemCode) {
        String t = tenants.read(tenant).tenantId();
        CustomerAccount a = account(t, accountNumber);
        CustomerItemReference x = itemReferences.findByTenantIdAndAccountIdAndCustomerItemCode(t, a.getId(), customerItemCode.trim())
                .filter(GovernedEntity::isActive)
                .orElseThrow(() -> new ApiException.NotFound("CustomerItemReference", a.getAccountNumber() + "/" + customerItemCode));
        return view(MasterType.ITEM_REFERENCE, x);
    }

    // ------------------------------------------------------------------ consent

    /** The latest ACTIVE consent decision for a purpose: GRANTED, WITHDRAWN or NONE (never asked = no consent). */
    public Map<String, Object> consent(String tenant, String code, String purpose) {
        String t = tenants.read(tenant).tenantId();
        Customer c = customer(t, code);
        String p = Rules.oneOf(purpose, Rules.CONSENT_PURPOSES, "purposeCode");
        Optional<CustomerConsent> latest = latestConsent(t, c, p);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("customerCode", c.getCode());
        r.put("purposeCode", p);
        r.put("decision", latest.map(x -> x.getDecision().name()).orElse("NONE"));
        r.put("consented", latest.map(x -> x.getDecision() == CustomerConsent.Decision.GRANTED).orElse(false));
        r.put("recordedAt", latest.map(CustomerConsent::getRecordedAt).orElse(null));
        r.put("policyVersion", latest.map(CustomerConsent::getPolicyVersion).orElse(null));
        return r;
    }

    private List<Map<String, Object>> currentConsents(String t, Customer c) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (String purpose : Rules.CONSENT_PURPOSES) {
            latestConsent(t, c, purpose).ifPresent(x -> list.add(view(MasterType.CONSENT, x)));
        }
        return list;
    }

    private Optional<CustomerConsent> latestConsent(String t, Customer c, String purpose) {
        return consents.findByTenantIdAndCustomerId(t, c.getId()).stream()
                .filter(x -> x.isActive() && x.getPurposeCode().equals(purpose))
                .max(Comparator.comparing(CustomerConsent::getRecordedAt).thenComparing(CustomerConsent::getId));
    }

    // ------------------------------------------------------------------ privacy requests due

    /** OPEN or REVIEW requests due within {@code days} (overdue ones included), soonest first. */
    public List<Map<String, Object>> privacyDue(String tenant, int days) {
        String t = tenants.read(tenant).tenantId();
        Instant now = clock.instant();
        Instant until = now.plus(Duration.ofDays(Math.max(0, days)));
        return privacyRequests.findByTenantIdAndRequestStatusInOrderByDueAtAsc(t, EnumSet.of(RequestStatus.OPEN, RequestStatus.REVIEW)).stream()
                .filter(x -> x.getLifecycleStatus() == Lifecycle.DRAFT && !x.getDueAt().isAfter(until))
                .map(x -> {
                    Map<String, Object> v = view(MasterType.PRIVACY_REQUEST, x);
                    v.put("overdue", x.getDueAt().isBefore(now));
                    v.put("daysLeft", Duration.between(now, x.getDueAt()).toDays());
                    return v;
                }).toList();
    }

    // ------------------------------------------------------------------ dashboard

    /** Customers per commercial status (DRAFT and ACTIVE records), for the dashboard. */
    public Map<String, Long> statusCounts(String tenantId) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Customer.Status s : Customer.Status.values()) {
            counts.put(s.name(), 0L);
        }
        customers.findByTenantId(tenantId, org.springframework.data.domain.Pageable.unpaged()).forEach(c -> {
            if (Rules.PENDING_OR_ACTIVE.contains(c.getLifecycleStatus()) && c.getStatus() != null) {
                counts.merge(c.getStatus().name(), 1L, Long::sum);
            }
        });
        return counts;
    }

    /** Accounts that cannot order right now (ACTIVE accounts of ACTIVE customers with a blocker), for the dashboard. */
    public List<Map<String, Object>> accountsNotReady(String tenantId) {
        List<Map<String, Object>> list = new ArrayList<>();
        accounts.findByTenantIdAndLifecycleStatus(tenantId, Lifecycle.ACTIVE).forEach(a -> {
            Customer c = customers.findById(a.getCustomerId()).orElseThrow();
            Map<String, Object> r = readiness(c, a, null);
            if (!Boolean.TRUE.equals(r.get("ready"))) {
                list.add(r);
            }
        });
        return list;
    }

    // ------------------------------------------------------------------ helpers

    private Customer customer(String t, String code) {
        return customers.findByTenantIdAndCode(t, code.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Customer", code));
    }

    private CustomerAccount account(String t, String accountNumber) {
        return accounts.findByTenantIdAndAccountNumber(t, accountNumber.trim())
                .orElseThrow(() -> new ApiException.NotFound("CustomerAccount", accountNumber));
    }

    private static Map<String, String> reason(String code, String message) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("message", message);
        return m;
    }

    private static Map<String, Object> addressSummary(CustomerAddress a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("addressCode", a.getAddressCode());
        m.put("city", a.getCity());
        m.put("subdivision", a.getSubdivision());
        m.put("postalCode", a.getPostalCode());
        m.put("countryCode", a.getCountryCode());
        m.put("validationStatus", a.getValidationStatus().name());
        return m;
    }

    private Map<String, Object> view(MasterType type, GovernedEntity e) {
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        return new LinkedHashMap<>(h.view(e));
    }

    private <E extends GovernedEntity> List<Map<String, Object>> live(List<E> list, MasterType type) {
        return list.stream().filter(Rules::live).map(e -> view(type, e)).toList();
    }

    private <E extends GovernedEntity> List<Map<String, Object>> periods(List<E> list, MasterType type, LocalDate today,
                                                                          java.util.function.Function<E, LocalDate> from,
                                                                          java.util.function.Function<E, LocalDate> to) {
        return list.stream().filter(Rules::live).sorted(Comparator.comparing(from)).map(e -> {
            Map<String, Object> v = view(type, e);
            v.put("currentToday", e.isActive() && Rules.covers(from.apply(e), to.apply(e), today));
            return v;
        }).toList();
    }
}
