package com.rollingstone.scm.item.catalog.handlers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.item.catalog.CodedHandler;
import com.rollingstone.scm.item.catalog.DetailHandler;
import com.rollingstone.scm.item.catalog.FieldSpec;
import com.rollingstone.scm.item.catalog.Lookups;
import com.rollingstone.scm.item.catalog.MasterType;
import com.rollingstone.scm.item.catalog.Requests;
import com.rollingstone.scm.item.common.error.ApiException;
import com.rollingstone.scm.item.model.*;
import com.rollingstone.scm.item.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.item.remote.OwnerServices;
import com.rollingstone.scm.item.remote.OwnerServices.Ref;

/** A list of items offered in one sales channel. Deactivation is refused while it has ACTIVE entries. */
@Component
public class AssortmentHandler extends CodedHandler<Assortment, Requests.AssortmentRequest> {

    private final Assortment.Repository repository;
    private final AssortmentItem.Repository entries;

    public AssortmentHandler(Lookups lookups, Assortment.Repository repository, AssortmentItem.Repository entries) {
        super(lookups);
        this.repository = repository;
        this.entries = entries;
    }

    @Override public MasterType type() { return MasterType.ASSORTMENT; }
    @Override public Class<Requests.AssortmentRequest> requestType() { return Requests.AssortmentRequest.class; }
    @Override public Assortment.Repository repository() { return repository; }
    @Override protected Assortment newEntity(String tenantId, String code) { return new Assortment(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(FieldSpec.options("channel", "Sales channel", Rules.CHANNELS, null).locked());
    }

    @Override
    protected void applyFields(Assortment a, Requests.AssortmentRequest r) {
        a.update(Rules.oneOf(r.channel(), Rules.CHANNELS, "channel"));
    }

    @Override
    protected void describe(Assortment a, Map<String, Object> v) {
        v.put("channel", a.getChannelRef());
    }

    @Override
    public long activeDependents(Assortment a) {
        return entries.countByTenantIdAndAssortmentIdAndLifecycleStatus(a.getTenantId(), a.getId(), Lifecycle.ACTIVE);
    }
}
