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

/**
 * One component of a kit (bundle) item: how many of it go into one kit. Kits may contain kits, but never themselves,
 * directly or further down (KIT_CYCLE): exploding such a kit would never end. Components counted in EA come in whole
 * units. The quantity is locked while ACTIVE: kits already assembled were built with it.
 */
@Component
public class KitComponentHandler extends DetailHandler<KitComponent, Requests.KitComponentRequest> {

    private final KitComponent.Repository repository;
    private final Item.Repository items;

    public KitComponentHandler(Lookups lookups, KitComponent.Repository repository, Item.Repository items) {
        super(lookups);
        this.repository = repository;
        this.items = items;
    }

    @Override public MasterType type() { return MasterType.KIT_COMPONENT; }
    @Override public Class<Requests.KitComponentRequest> requestType() { return Requests.KitComponentRequest.class; }
    @Override public KitComponent.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("kitItemCode", "Kit item", MasterType.ITEM, null).fixed(),
                FieldSpec.ref("componentItemCode", "Component item", MasterType.ITEM, null).fixed(),
                FieldSpec.decimal("quantity", "Quantity per kit", true, "In the component's base unit").locked());
    }

    @Override
    public KitComponent create(String tenantId, Requests.KitComponentRequest r) {
        Item kit = lookups.require(items, tenantId, r.kitItemCode(), MasterType.ITEM, "kitItemCode");
        Item component = lookups.require(items, tenantId, r.componentItemCode(), MasterType.ITEM, "componentItemCode");
        if (kit.getId().equals(component.getId())) {
            throw new ApiException.BusinessRule("SAME_ITEM", "A kit cannot contain itself");
        }
        if (repository.findByTenantIdAndKitItemIdAndComponentItemId(tenantId, kit.getId(), component.getId()).isPresent()) {
            throw new ApiException.Conflict("COMPONENT_EXISTS", component.getCode() + " is already a component of " + kit.getCode() + "; change its quantity");
        }
        if (reaches(component.getId(), kit.getId(), tenantId, new java.util.HashSet<>())) {
            throw new ApiException.BusinessRule("KIT_CYCLE", component.getCode() + " contains " + kit.getCode()
                    + " (directly or in a sub-kit); a kit cannot end up containing itself");
        }
        KitComponent k = new KitComponent(tenantId);
        fill(k, kit, component, r);
        return k;
    }

    /** True when kit {@code from} contains {@code target} somewhere below it (live components only). */
    boolean reaches(Long from, Long target, String tenantId, java.util.Set<Long> seen) {
        if (!seen.add(from)) {
            return false;
        }
        for (KitComponent c : repository.findByTenantIdAndKitItemId(tenantId, from)) {
            if (Rules.live(c) && (c.getComponentItemId().equals(target) || reaches(c.getComponentItemId(), target, tenantId, seen))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void apply(KitComponent k, Requests.KitComponentRequest r) {
        fill(k, lookups.require(items, k.getTenantId(), r.kitItemCode(), MasterType.ITEM, "kitItemCode"),
                lookups.require(items, k.getTenantId(), r.componentItemCode(), MasterType.ITEM, "componentItemCode"), r);
    }

    private void fill(KitComponent k, Item kit, Item component, Requests.KitComponentRequest r) {
        if ("EA".equals(component.getBaseUomRef()) && r.quantity().stripTrailingZeros().scale() > 0) {
            throw new ApiException.BusinessRule("FRACTIONAL_QUANTITY", component.getCode() + " is counted in EA (whole units); "
                    + Rules.plain(r.quantity()) + " is not a whole number");
        }
        k.update(kit.getId(), component.getId(), r.quantity().setScale(6, java.math.RoundingMode.UNNECESSARY));
    }

    @Override
    protected void describe(KitComponent k, Map<String, Object> v) {
        v.put("kitItemCode", lookups.code(items, k.getKitItemId()));
        v.put("componentItemCode", lookups.code(items, k.getComponentItemId()));
        v.put("quantity", Rules.num(k.getQuantity()));
    }

    @Override
    public List<GovernedEntity> parents(KitComponent k) {
        return List.of(items.findById(k.getKitItemId()).orElseThrow(), items.findById(k.getComponentItemId()).orElseThrow());
    }

    @Override
    public String summary(KitComponent k) {
        return lookups.code(items, k.getKitItemId()) + " contains " + Rules.plain(k.getQuantity()) + " x " + lookups.code(items, k.getComponentItemId());
    }
}
