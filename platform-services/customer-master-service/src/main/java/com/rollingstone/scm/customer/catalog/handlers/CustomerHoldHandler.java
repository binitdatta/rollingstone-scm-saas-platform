package com.rollingstone.scm.customer.catalog.handlers;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.CustomerAccount;
import com.rollingstone.scm.customer.model.CustomerHold;
import com.rollingstone.scm.customer.model.CustomerHold.HoldType;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.remote.OwnerServices;
import com.rollingstone.scm.customer.remote.OwnerServices.Ref;

/**
 * A hold on an account: CREDIT, COMPLIANCE, FRAUD or OPERATIONAL, with a reason code from reference data. A hold is
 * proposed (DRAFT), placed when a second person approves it (placedAt) and released by deactivating it (releasedAt,
 * releasedBy). While any hold is placed the account is not ready for orders; a FRAUD or COMPLIANCE hold also blocks
 * the whole customer (customerStatus BLOCKED). A released hold stays released: place a new one.
 */
@Component
public class CustomerHoldHandler extends DetailHandler<CustomerHold, Requests.CustomerHoldRequest> {

    private final CustomerHold.Repository repository;
    private final CustomerRefs refs;
    private final OwnerServices owners;
    private final CustomerStatus customerStatus;
    private final Clock clock;

    public CustomerHoldHandler(Lookups lookups, CustomerHold.Repository repository, CustomerRefs refs, OwnerServices owners,
                               CustomerStatus customerStatus, Clock clock) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.owners = owners;
        this.customerStatus = customerStatus;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.CUSTOMER_HOLD; }
    @Override public Class<Requests.CustomerHoldRequest> requestType() { return Requests.CustomerHoldRequest.class; }
    @Override public CustomerHold.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("accountNumber", "Account number", true, null).fixed(),
                FieldSpec.options("holdType", "Hold type", List.of("CREDIT", "COMPLIANCE", "FRAUD", "OPERATIONAL"),
                        "FRAUD and COMPLIANCE block the whole customer").locked(),
                FieldSpec.text("reasonCode", "Reason", true, "Reason code from reference data, e.g. CXL_CREDIT_HOLD").locked());
    }

    @Override
    public CustomerHold create(String tenantId, Requests.CustomerHoldRequest r) {
        CustomerAccount account = refs.account(tenantId, r.accountNumber());
        CustomerHold h = new CustomerHold(tenantId);
        h.setAccountId(account.getId());
        h.setPlacedAt(clock.instant());   // proposed now; set again when the hold is placed (approved)
        fill(h, r);
        return h;
    }

    @Override
    public void apply(CustomerHold h, Requests.CustomerHoldRequest r) {
        if (h.getReleasedAt() != null) {
            throw new ApiException.BusinessRule("HOLD_RELEASED", "Hold #" + h.getId() + " was released on " + h.getReleasedAt()
                    + "; it is history now. Place a new hold instead.");
        }
        fill(h, r);
    }

    private void fill(CustomerHold h, Requests.CustomerHoldRequest r) {
        HoldType type = Rules.oneOf(r.holdType(), HoldType.class, "holdType");
        repository.findByTenantIdAndAccountId(h.getTenantId(), h.getAccountId()).stream()
                .filter(o -> !o.getId().equals(h.getId()) && o.getHoldType() == type && Rules.PENDING_OR_ACTIVE.contains(o.getLifecycleStatus()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("HOLD_EXISTS", "Account " + refs.accountNumber(h.getAccountId()) + " already has a "
                            + type + " hold (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
                });
        String reason = r.reasonCode().trim();
        if (!reason.equals(h.getReasonCode())) {
            owners.requireActive(h.getTenantId(), List.of(Ref.reasonCode(reason, "reasonCode")));
        }
        h.setHoldType(type);
        h.setReasonCode(reason);
    }

    @Override
    protected void describe(CustomerHold h, Map<String, Object> v) {
        v.put("accountNumber", refs.accountNumber(h.getAccountId()));
        v.put("holdType", h.getHoldType().name());
        v.put("reasonCode", h.getReasonCode());
        v.put("placedAt", h.getPlacedAt());
        v.put("releasedAt", h.getReleasedAt());
        v.put("releasedBy", h.getReleasedBy());
    }

    @Override
    public List<GovernedEntity> parents(CustomerHold h) {
        return List.of(refs.accountById(h.getAccountId()));
    }

    @Override
    public void onActivated(CustomerHold h, String who, Instant now, String comment, boolean reactivation) {
        if (reactivation) {
            throw new ApiException.BusinessRule("HOLD_RELEASED", "Hold #" + h.getId() + " was released on " + h.getReleasedAt()
                    + "; a released hold is not placed again. Place a new hold instead.");
        }
        h.setPlacedAt(now);
        CustomerAccount account = refs.accountById(h.getAccountId());
        repository.saveAndFlush(h);
        customerStatus.refresh(refs.customerById(account.getCustomerId()), who, now, h.getHoldType() + " hold #" + h.getId() + " placed");
    }

    @Override
    public void onDeactivated(CustomerHold h, String who, Instant now) {
        h.setReleasedAt(now);
        h.setReleasedBy(who);
        repository.saveAndFlush(h);
        CustomerAccount account = refs.accountById(h.getAccountId());
        customerStatus.refresh(refs.customerById(account.getCustomerId()), who, now, h.getHoldType() + " hold #" + h.getId() + " released");
    }

    @Override
    public String summary(CustomerHold h) {
        return refs.accountNumber(h.getAccountId()) + " " + h.getHoldType() + " hold (" + h.getReasonCode() + ")";
    }
}
