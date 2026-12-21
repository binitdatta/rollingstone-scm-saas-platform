package com.rollingstone.scm.ordermanagement.catalog.handlers;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.ordermanagement.catalog.FieldSpec;
import com.rollingstone.scm.ordermanagement.catalog.MasterType;
import com.rollingstone.scm.ordermanagement.catalog.Requests.SalesChannelRequest;
import com.rollingstone.scm.ordermanagement.catalog.TypeHandler;
import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;
import com.rollingstone.scm.ordermanagement.model.SalesChannel;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices;
import com.rollingstone.scm.ordermanagement.tenant.TenantRegistry;

/**
 * Sales channels: where orders come from and, optionally, the facility their orders ship from by default (checked with
 * enterprise-service; not in the platform template, because facility codes belong to a tenant). A channel with open
 * orders cannot be deactivated (IN_USE).
 */
@Component
public class SalesChannelHandler extends TypeHandler<SalesChannel, SalesChannelRequest> {

    /** Orders that are finished and no longer need their channel. */
    static final EnumSet<OrderHeader.Status> FINISHED = EnumSet.of(OrderHeader.Status.SHIPPED, OrderHeader.Status.CLOSED, OrderHeader.Status.CANCELLED);

    private final SalesChannel.Repository repository;
    private final OrderHeader.Repository orders;
    private final RemoteServices remote;

    public SalesChannelHandler(SalesChannel.Repository repository, OrderHeader.Repository orders, RemoteServices remote) {
        this.repository = repository;
        this.orders = orders;
        this.remote = remote;
    }

    @Override public MasterType type() { return MasterType.SALES_CHANNEL; }
    @Override public Class<SalesChannelRequest> requestType() { return SalesChannelRequest.class; }
    @Override public GovernedRepository<SalesChannel> repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("code", "Channel code", true, "e.g. WEB, CALL_CENTER. Cannot change later.").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.text("channelType", "Channel type", true, String.join(", ", SalesChannel.TYPES)),
                FieldSpec.text("defaultFacilityCode", "Ships from (default)", false,
                        "Facility code in enterprise data, used when an order names no ship-from facility. Not in the platform template."));
    }

    @Override
    public SalesChannel create(String tenantId, SalesChannelRequest r) {
        String code = r.code().trim().toUpperCase(Locale.ROOT);
        if (repository.existsByTenantIdAndCode(tenantId, code)) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "SalesChannel '" + code + "' already exists");
        }
        SalesChannel c = new SalesChannel(tenantId, code);
        apply(c, r);
        return c;
    }

    @Override
    public void apply(SalesChannel c, SalesChannelRequest r) {
        if (r.code() != null && !r.code().trim().toUpperCase(Locale.ROOT).equals(c.getCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a SalesChannel can never change");
        }
        String type = r.channelType().trim().toUpperCase(Locale.ROOT);
        if (!SalesChannel.TYPES.contains(type)) {
            throw new ApiException.BusinessRule("UNKNOWN_CHANNEL_TYPE", "channelType must be one of " + SalesChannel.TYPES);
        }
        String facility = r.defaultFacilityCode() == null || r.defaultFacilityCode().isBlank() ? null : r.defaultFacilityCode().trim().toUpperCase(Locale.ROOT);
        if (facility != null) {
            if (TenantRegistry.PLATFORM.equals(c.getTenantId())) {
                throw new ApiException.BusinessRule("NO_FACILITY_IN_TEMPLATE",
                        "defaultFacilityCode: facility codes belong to a tenant; set it on the tenant's own channel");
            }
            remote.requireFacility(c.getTenantId(), facility, "defaultFacilityCode");
        }
        c.setName(r.name().trim());
        c.setChannelType(type);
        c.setDefaultFacilityRef(facility);
    }

    @Override
    protected void describe(SalesChannel c, Map<String, Object> v) {
        v.put("code", c.getCode());
        v.put("name", c.getName());
        v.put("channelType", c.getChannelType());
        v.put("defaultFacilityCode", c.getDefaultFacilityRef());
    }

    @Override
    public Optional<SalesChannel> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<SalesChannel> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, status, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("code")));
    }

    @Override public String key(SalesChannel c) { return c.getCode(); }

    @Override
    public String summary(SalesChannel c) {
        return c.getCode() + " - " + c.getName();
    }

    @Override
    public long activeDependents(SalesChannel c) {
        return orders.countByTenantIdAndChannelIdAndStatusNotIn(c.getTenantId(), c.getId(), FINISHED);
    }
}
