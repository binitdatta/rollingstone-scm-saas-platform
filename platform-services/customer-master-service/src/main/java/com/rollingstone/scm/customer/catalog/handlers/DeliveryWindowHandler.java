package com.rollingstone.scm.customer.catalog.handlers;

import java.time.DayOfWeek;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.AccountAddress;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerAccount;
import com.rollingstone.scm.customer.model.CustomerAddress;
import com.rollingstone.scm.customer.model.CustomerDeliveryWindow;
import com.rollingstone.scm.customer.model.GovernedEntity;

/**
 * When a ship-to of an account receives deliveries: a weekday (1 = Monday .. 7 = Sunday) and a local wall-clock
 * window in the ship-to's IANA time zone (06:00-14:00 America/Chicago). The address must be a SHIP_TO of the account;
 * windows of one ship-to and day may not overlap, and all windows of one ship-to use the same time zone.
 */
@Component
public class DeliveryWindowHandler extends DetailHandler<CustomerDeliveryWindow, Requests.DeliveryWindowRequest> {

    private final CustomerDeliveryWindow.Repository repository;
    private final AccountAddress.Repository accountAddresses;
    private final CustomerRefs refs;

    public DeliveryWindowHandler(Lookups lookups, CustomerDeliveryWindow.Repository repository, AccountAddress.Repository accountAddresses,
                                 CustomerRefs refs) {
        super(lookups);
        this.repository = repository;
        this.accountAddresses = accountAddresses;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.DELIVERY_WINDOW; }
    @Override public Class<Requests.DeliveryWindowRequest> requestType() { return Requests.DeliveryWindowRequest.class; }
    @Override public CustomerDeliveryWindow.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("accountNumber", "Account number", true, null).fixed(),
                FieldSpec.text("addressCode", "Ship-to address code", true, "A SHIP_TO of the account").fixed(),
                FieldSpec.number("weekday", "Weekday", true, "1 = Monday .. 7 = Sunday"),
                FieldSpec.text("startLocal", "From (local time)", true, "HH:mm, e.g. 06:00"),
                FieldSpec.text("endLocal", "To (local time)", true, "HH:mm, e.g. 14:00"),
                FieldSpec.text("timeZone", "Time zone", true, "IANA, e.g. America/Chicago"));
    }

    @Override
    public CustomerDeliveryWindow create(String tenantId, Requests.DeliveryWindowRequest r) {
        CustomerDeliveryWindow w = new CustomerDeliveryWindow(tenantId);
        CustomerAccount account = refs.account(tenantId, r.accountNumber());
        Customer customer = refs.customerById(account.getCustomerId());
        CustomerAddress address = refs.address(customer, r.addressCode());
        boolean shipTo = accountAddresses.findByTenantIdAndAccountId(tenantId, account.getId()).stream()
                .anyMatch(x -> x.getAddressId().equals(address.getId()) && x.getAddressRole() == AccountAddress.AddressRole.SHIP_TO && Rules.live(x));
        if (!shipTo) {
            throw new ApiException.BusinessRule("NOT_A_SHIP_TO", address.getAddressCode() + " is not a SHIP_TO of account "
                    + account.getAccountNumber() + "; add it under Ship-to / bill-to first");
        }
        w.setCustomerId(customer.getId());
        w.setAccountId(account.getId());
        w.setAddressId(address.getId());
        fill(w, r);
        return w;
    }

    @Override
    public void apply(CustomerDeliveryWindow w, Requests.DeliveryWindowRequest r) {
        fill(w, r);
    }

    private void fill(CustomerDeliveryWindow w, Requests.DeliveryWindowRequest r) {
        if (!r.startLocal().isBefore(r.endLocal())) {
            throw new ApiException.BusinessRule("INVALID_WINDOW", "startLocal (" + r.startLocal() + ") must be before endLocal ("
                    + r.endLocal() + "); a window past midnight is two windows, one on each day");
        }
        String zone = Rules.timeZone(r.timeZone()).getId();
        for (CustomerDeliveryWindow o : repository.findByTenantIdAndAccountIdAndAddressId(w.getTenantId(), w.getAccountId(), w.getAddressId())) {
            if (o.getId().equals(w.getId()) || !Rules.live(o)) {
                continue;
            }
            if (!o.getTimeZone().equals(zone)) {
                throw new ApiException.BusinessRule("TIME_ZONE_MISMATCH", "The other windows of this ship-to use " + o.getTimeZone()
                        + "; a ship-to is in one time zone");
            }
            if (o.getWeekday().equals(r.weekday()) && Rules.overlaps(o.getStartLocal(), o.getEndLocal(), r.startLocal(), r.endLocal())) {
                throw new ApiException.Conflict("DELIVERY_WINDOW_OVERLAP", "On " + DayOfWeek.of(r.weekday()) + " this ship-to already receives "
                        + o.getStartLocal() + "-" + o.getEndLocal() + " (#" + o.getId() + ")");
            }
        }
        w.setWeekday(r.weekday());
        w.setStartLocal(r.startLocal());
        w.setEndLocal(r.endLocal());
        w.setTimeZone(zone);
    }

    @Override
    protected void describe(CustomerDeliveryWindow w, Map<String, Object> v) {
        v.put("accountNumber", refs.accountNumber(w.getAccountId()));
        v.put("addressCode", refs.addressCode(w.getAddressId()));
        v.put("weekday", w.getWeekday());
        v.put("dayName", w.getWeekday() == null ? null : DayOfWeek.of(w.getWeekday()).name());
        v.put("startLocal", w.getStartLocal() == null ? null : w.getStartLocal().toString());
        v.put("endLocal", w.getEndLocal() == null ? null : w.getEndLocal().toString());
        v.put("timeZone", w.getTimeZone());
    }

    @Override
    public List<GovernedEntity> parents(CustomerDeliveryWindow w) {
        return List.of(refs.accountById(w.getAccountId()), refs.addressById(w.getAddressId()));
    }

    @Override
    public String summary(CustomerDeliveryWindow w) {
        return refs.accountNumber(w.getAccountId()) + " " + refs.addressCode(w.getAddressId()) + " " + DayOfWeek.of(w.getWeekday())
                + " " + w.getStartLocal() + "-" + w.getEndLocal();
    }
}
