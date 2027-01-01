package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.ordermanagement.catalog.FieldSpec;
import com.rollingstone.scm.ordermanagement.catalog.MasterType;
import com.rollingstone.scm.ordermanagement.catalog.Requests.ReturnPolicyRequest;
import com.rollingstone.scm.ordermanagement.catalog.TypeHandler;
import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;
import com.rollingstone.scm.ordermanagement.model.SalesChannel;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices;

/**
 * Return policies: governed like every setup record (a second person approves). At most one is ACTIVE per channel, and
 * one without a channel for all the others. A return keeps the terms it was requested under, so a changed policy never
 * changes a return that is already on its way.
 */
@Component
public class ReturnPolicyHandler extends TypeHandler<ReturnPolicy, ReturnPolicyRequest> {

    private final ReturnPolicy.Repository repository;
    private final SalesChannel.Repository channels;
    private final RemoteServices remote;

    public ReturnPolicyHandler(ReturnPolicy.Repository repository, SalesChannel.Repository channels, RemoteServices remote) {
        this.repository = repository;
        this.channels = channels;
        this.remote = remote;
    }

    @Override public MasterType type() { return MasterType.RETURN_POLICY; }
    @Override public Class<ReturnPolicyRequest> requestType() { return ReturnPolicyRequest.class; }
    @Override public GovernedRepository<ReturnPolicy> repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("code", "Policy code", true, "e.g. STANDARD. Cannot change later.").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.text("channelCode", "Sales channel", false, "Leave empty for every channel that has no policy of its own."),
                FieldSpec.number("returnDays", "Days to return", true, "Counted from the day the goods shipped. Later requests need an order manager."),
                FieldSpec.decimal("autoApproveLimit", "Approved automatically up to", true,
                        "Value of everything returned of one order; more than this needs an order manager. 0 = always."),
                FieldSpec.text("limitCurrency", "Currency of the limit", true, "ISO 4217, e.g. USD. Orders in another currency need an order manager."),
                FieldSpec.decimal("restockingFeePct", "Restocking fee %", true, "Kept from the refund when the customer changed their mind; never when we are at fault."));
    }

    @Override
    public ReturnPolicy create(String tenantId, ReturnPolicyRequest r) {
        String code = r.code().trim().toUpperCase(Locale.ROOT);
        if (repository.existsByTenantIdAndCode(tenantId, code)) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "ReturnPolicy '" + code + "' already exists");
        }
        ReturnPolicy p = new ReturnPolicy(tenantId, code);
        apply(p, r);
        return p;
    }

    @Override
    public void apply(ReturnPolicy p, ReturnPolicyRequest r) {
        if (r.code() != null && !r.code().trim().toUpperCase(Locale.ROOT).equals(p.getCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a ReturnPolicy can never change");
        }
        String channel = r.channelCode() == null || r.channelCode().isBlank() ? null : r.channelCode().trim().toUpperCase(Locale.ROOT);
        if (channel != null && !channels.existsByTenantIdAndCode(p.getTenantId(), channel)) {
            throw new ApiException.BusinessRule("UNKNOWN_CHANNEL", "channelCode: there is no sales channel " + channel);
        }
        String currency = r.limitCurrency().trim().toUpperCase(Locale.ROOT);
        if (!currency.equals(p.getLimitCurrency())) {
            remote.requireActive(p.getTenantId(), List.of(RemoteServices.Ref.currency(currency, "limitCurrency")));
        }
        p.setName(r.name().trim());
        p.setChannelCode(channel);
        p.setReturnDays(r.returnDays());
        p.setAutoApproveLimit(r.autoApproveLimit());
        p.setLimitCurrency(currency);
        p.setRestockingFeePct(r.restockingFeePct());
        if (p.isActive()) { // an ACTIVE policy edited in place
            readyToActivate(p);
        }
    }

    /** Two ACTIVE policies for one channel would make the terms a matter of luck. */
    @Override
    public void readyToActivate(ReturnPolicy p) {
        for (ReturnPolicy other : repository.findByTenantIdAndLifecycleStatusOrderById(p.getTenantId(), GovernedEntity.Lifecycle.ACTIVE)) {
            if (!other.getId().equals(p.getId()) && Objects.equals(other.getChannelCode(), p.getChannelCode())) {
                throw new ApiException.BusinessRule("POLICY_EXISTS_FOR_CHANNEL", "Policy " + other.getCode() + " is already active for "
                        + (p.getChannelCode() == null ? "all channels" : "channel " + p.getChannelCode()) + ": change that one, or deactivate it first");
            }
        }
    }

    @Override
    protected void describe(ReturnPolicy p, Map<String, Object> v) {
        v.put("code", p.getCode());
        v.put("name", p.getName());
        v.put("channelCode", p.getChannelCode());
        v.put("returnDays", p.getReturnDays());
        v.put("autoApproveLimit", plain(p.getAutoApproveLimit()));
        v.put("limitCurrency", p.getLimitCurrency());
        v.put("restockingFeePct", plain(p.getRestockingFeePct()));
    }

    private static BigDecimal plain(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    @Override
    public Optional<ReturnPolicy> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<ReturnPolicy> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, status, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("code")));
    }

    @Override public String key(ReturnPolicy p) { return p.getCode(); }

    @Override
    public String summary(ReturnPolicy p) {
        return p.getCode() + " - " + p.getName();
    }
}
