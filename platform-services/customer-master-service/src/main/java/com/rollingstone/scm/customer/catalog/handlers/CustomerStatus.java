package com.rollingstone.scm.customer.catalog.handlers;

import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.change.ChangeRecorder;
import com.rollingstone.scm.customer.change.MasterDataService;
import com.rollingstone.scm.customer.change.BusinessAudit;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerAccount;
import com.rollingstone.scm.customer.model.CustomerHold;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;

/**
 * The commercial status a customer shows order capture: PENDING until approved, ACTIVE, BLOCKED while a FRAUD or
 * COMPLIANCE hold is placed on any of its accounts, CLOSED once deactivated. A CREDIT or OPERATIONAL hold stops the
 * one account (see order readiness), not the customer. Changes made here by a hold are their own event,
 * CustomerStatusChanged, on the customer.
 */
@Component
public class CustomerStatus {

    public static final Set<CustomerHold.HoldType> BLOCKING = EnumSet.of(CustomerHold.HoldType.FRAUD, CustomerHold.HoldType.COMPLIANCE);

    private final Customer.Repository customers;
    private final CustomerAccount.Repository accounts;
    private final CustomerHold.Repository holds;
    private final ChangeRecorder recorder;
    private final CustomerHandler customerHandler;

    public CustomerStatus(Customer.Repository customers, CustomerAccount.Repository accounts, CustomerHold.Repository holds,
                          ChangeRecorder recorder, @Lazy CustomerHandler customerHandler) {
        this.customers = customers;
        this.accounts = accounts;
        this.holds = holds;
        this.recorder = recorder;
        this.customerHandler = customerHandler;
    }

    /** True while a FRAUD or COMPLIANCE hold is ACTIVE (placed, not released) on one of the customer's accounts. */
    public boolean blocked(Customer c) {
        return accounts.findByTenantIdAndCustomerId(c.getTenantId(), c.getId()).stream()
                .flatMap(a -> holds.findByTenantIdAndAccountId(c.getTenantId(), a.getId()).stream())
                .anyMatch(h -> h.getLifecycleStatus() == Lifecycle.ACTIVE && BLOCKING.contains(h.getHoldType()));
    }

    public Customer.Status expected(Customer c) {
        return Rules.customerStatus(c.getLifecycleStatus(), c.getLifecycleStatus() == Lifecycle.ACTIVE && blocked(c));
    }

    /** Recomputes the status after a hold was placed or released; records CustomerStatusChanged when it moved. */
    public void refresh(Customer c, String who, Instant now, String why) {
        Customer.Status from = c.getStatus();
        Customer.Status to = expected(c);
        if (from == to) {
            return;
        }
        c.setStatus(to);
        c.touch(who, now);
        customers.saveAndFlush(c);
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("from", from == null ? null : from.name());
        change.put("to", to.name());
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("customerStatus", change);
        recorder.record(MasterType.CUSTOMER, c, c.getCode(), BusinessAudit.Operation.UPDATE, "StatusChanged", changes, why,
                MasterDataService.redact(customerHandler, customerHandler.view(c)));
    }
}
