package com.rollingstone.scm.customer.catalog.handlers;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerChannel;
import com.rollingstone.scm.customer.model.GovernedEntity;

/**
 * How a sales channel knows the customer: the web shop's customer number, a marketplace buyer id, an EDI partner id.
 * Channels have no owner service yet, so channelCode is a free code (WEBSHOP, AMAZON, EDI). One channel identity points
 * at one customer at a time: the same channel + channel customer code may not overlap in time.
 */
@Component
public class CustomerChannelHandler extends DetailHandler<CustomerChannel, Requests.CustomerChannelRequest> {

    private final CustomerChannel.Repository repository;
    private final CustomerRefs refs;

    public CustomerChannelHandler(Lookups lookups, CustomerChannel.Repository repository, CustomerRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.CUSTOMER_CHANNEL; }
    @Override public Class<Requests.CustomerChannelRequest> requestType() { return Requests.CustomerChannelRequest.class; }
    @Override public CustomerChannel.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("customerCode", "Customer", MasterType.CUSTOMER, null).fixed(),
                FieldSpec.text("channelCode", "Channel", true, "e.g. WEBSHOP, AMAZON, EDI").fixed(),
                FieldSpec.text("channelCustomerCode", "Customer id in the channel", true, "e.g. the web shop customer number").fixed(),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null).locked(),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open-ended"));
    }

    @Override
    public CustomerChannel create(String tenantId, Requests.CustomerChannelRequest r) {
        CustomerChannel ch = new CustomerChannel(tenantId);
        Customer c = refs.customer(tenantId, r.customerCode());
        ch.setCustomerId(c.getId());
        ch.setChannelRef(r.channelCode());
        ch.setChannelCustomerCode(r.channelCustomerCode().trim());
        fill(ch, r);
        return ch;
    }

    @Override
    public void apply(CustomerChannel ch, Requests.CustomerChannelRequest r) {
        fill(ch, r);
    }

    private void fill(CustomerChannel ch, Requests.CustomerChannelRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        repository.findByTenantIdAndChannelRefAndChannelCustomerCode(ch.getTenantId(), ch.getChannelRef(), ch.getChannelCustomerCode()).stream()
                .filter(o -> !o.getId().equals(ch.getId()) && (Rules.live(o) || o.getValidFrom().equals(r.validFrom()))
                        && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("CHANNEL_IDENTITY_OVERLAP", ch.getChannelRef() + " customer " + ch.getChannelCustomerCode()
                            + " already points at customer " + refs.customerCode(o.getCustomerId()) + " from " + o.getValidFrom()
                            + (o.getValidTo() == null ? "" : " to " + o.getValidTo()) + " (#" + o.getId() + ")");
                });
        ch.setValidFrom(r.validFrom());
        ch.setValidTo(r.validTo());
    }

    @Override
    protected void describe(CustomerChannel ch, Map<String, Object> v) {
        v.put("customerCode", refs.customerCode(ch.getCustomerId()));
        v.put("channelCode", ch.getChannelRef());
        v.put("channelCustomerCode", ch.getChannelCustomerCode());
        v.put("validFrom", ch.getValidFrom());
        v.put("validTo", ch.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(CustomerChannel ch) {
        return List.of(refs.customerById(ch.getCustomerId()));
    }

    @Override
    public String summary(CustomerChannel ch) {
        return ch.getChannelRef() + ":" + ch.getChannelCustomerCode() + " -> " + refs.customerCode(ch.getCustomerId());
    }
}
