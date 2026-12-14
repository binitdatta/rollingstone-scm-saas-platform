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

/** How an item must be handled. A non-stackable profile cannot have a stack limit. Part of the platform template. */
@Component
public class HandlingProfileHandler extends CodedHandler<HandlingProfile, Requests.HandlingProfileRequest> {

    private final HandlingProfile.Repository repository;
    private final Item.Repository items;

    public HandlingProfileHandler(Lookups lookups, HandlingProfile.Repository repository, Item.Repository items) {
        super(lookups);
        this.repository = repository;
        this.items = items;
    }

    @Override public MasterType type() { return MasterType.HANDLING_PROFILE; }
    @Override public Class<Requests.HandlingProfileRequest> requestType() { return Requests.HandlingProfileRequest.class; }
    @Override public HandlingProfile.Repository repository() { return repository; }
    @Override protected HandlingProfile newEntity(String tenantId, String code) { return new HandlingProfile(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.bool("fragile", "Fragile", "Breaks when dropped: no conveyor drops, padded packing"),
                FieldSpec.bool("stackable", "Stackable", "Other cartons may be placed on top"),
                FieldSpec.number("maxStackCount", "Max stack count", false, "How many cartons high, at most; only for stackable"),
                FieldSpec.bool("requiresOrientation", "This side up", "Must stay upright (liquids, appliances)"));
    }

    @Override
    protected void applyFields(HandlingProfile p, Requests.HandlingProfileRequest r) {
        boolean stackable = r.stackable() == null || r.stackable();
        if (!stackable && r.maxStackCount() != null) {
            throw new ApiException.BusinessRule("STACKING_CONFLICT", "A non-stackable profile cannot have maxStackCount; leave it empty or make it stackable");
        }
        p.update(Boolean.TRUE.equals(r.fragile()), stackable, r.maxStackCount(), Boolean.TRUE.equals(r.requiresOrientation()));
    }

    @Override
    protected void describe(HandlingProfile p, Map<String, Object> v) {
        v.put("fragile", p.getFragile());
        v.put("stackable", p.getStackable());
        v.put("maxStackCount", p.getMaxStackCount());
        v.put("requiresOrientation", p.getRequiresOrientation());
    }

    @Override
    public long activeDependents(HandlingProfile p) {
        return items.countByTenantIdAndHandlingProfileIdAndLifecycleStatus(p.getTenantId(), p.getId(), Lifecycle.ACTIVE);
    }
}
