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
 * An approved substitute for an item (offered when it is out of stock), in priority order: 1 is tried first. The
 * quantity ratio says how many substitute base units replace one: a 2-pack for two singles is 0.5.
 */
@Component
public class ItemSubstitutionHandler extends DetailHandler<ItemSubstitution, Requests.ItemSubstitutionRequest> {

    private final ItemSubstitution.Repository repository;
    private final Item.Repository items;

    public ItemSubstitutionHandler(Lookups lookups, ItemSubstitution.Repository repository, Item.Repository items) {
        super(lookups);
        this.repository = repository;
        this.items = items;
    }

    @Override public MasterType type() { return MasterType.ITEM_SUBSTITUTION; }
    @Override public Class<Requests.ItemSubstitutionRequest> requestType() { return Requests.ItemSubstitutionRequest.class; }
    @Override public ItemSubstitution.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("itemCode", "Item", MasterType.ITEM, "The item that is out of stock").fixed(),
                FieldSpec.ref("substituteItemCode", "Substitute", MasterType.ITEM, null).fixed(),
                FieldSpec.number("priority", "Priority", true, "1 is offered first; unique per item"),
                FieldSpec.decimal("quantityRatio", "Quantity ratio", true, "Substitute units per unit of the item (1 = one for one)"));
    }

    @Override
    public ItemSubstitution create(String tenantId, Requests.ItemSubstitutionRequest r) {
        Item item = lookups.require(items, tenantId, r.itemCode(), MasterType.ITEM, "itemCode");
        Item sub = lookups.require(items, tenantId, r.substituteItemCode(), MasterType.ITEM, "substituteItemCode");
        if (item.getId().equals(sub.getId())) {
            throw new ApiException.BusinessRule("SAME_ITEM", "An item cannot substitute itself");
        }
        if (repository.findByTenantIdAndItemIdAndSubstituteItemId(tenantId, item.getId(), sub.getId()).isPresent()) {
            throw new ApiException.Conflict("SUBSTITUTION_EXISTS", sub.getCode() + " is already a substitute for " + item.getCode());
        }
        ItemSubstitution s = new ItemSubstitution(tenantId);
        fill(s, item, sub, r);
        return s;
    }

    @Override
    public void apply(ItemSubstitution s, Requests.ItemSubstitutionRequest r) {
        fill(s, lookups.require(items, s.getTenantId(), r.itemCode(), MasterType.ITEM, "itemCode"),
                lookups.require(items, s.getTenantId(), r.substituteItemCode(), MasterType.ITEM, "substituteItemCode"), r);
    }

    private void fill(ItemSubstitution s, Item item, Item sub, Requests.ItemSubstitutionRequest r) {
        for (ItemSubstitution o : repository.findByTenantIdAndItemId(s.getTenantId(), item.getId())) {
            if ((s.getId() == null || !o.getId().equals(s.getId())) && Rules.live(o) && o.getPriority().equals(r.priority())) {
                throw new ApiException.Conflict("PRIORITY_TAKEN", "Priority " + r.priority() + " for " + item.getCode() + " is already "
                        + lookups.code(items, o.getSubstituteItemId()) + "; choose another priority");
            }
        }
        s.update(item.getId(), sub.getId(), r.priority(), r.quantityRatio().setScale(6, java.math.RoundingMode.UNNECESSARY));
    }

    @Override
    protected void describe(ItemSubstitution s, Map<String, Object> v) {
        v.put("itemCode", lookups.code(items, s.getItemId()));
        v.put("substituteItemCode", lookups.code(items, s.getSubstituteItemId()));
        v.put("priority", s.getPriority());
        v.put("quantityRatio", Rules.num(s.getQuantityRatio()));
    }

    @Override
    public List<GovernedEntity> parents(ItemSubstitution s) {
        return List.of(items.findById(s.getItemId()).orElseThrow(), items.findById(s.getSubstituteItemId()).orElseThrow());
    }

    @Override
    public String summary(ItemSubstitution s) {
        return lookups.code(items, s.getItemId()) + " -> " + lookups.code(items, s.getSubstituteItemId()) + " (priority " + s.getPriority() + ")";
    }
}
