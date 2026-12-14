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

/** One variant attribute of an item (COLOR = Red). One value per attribute and item. */
@Component
public class ItemVariantAttributeHandler extends DetailHandler<ItemVariantAttribute, Requests.ItemVariantAttributeRequest> {

    private final ItemVariantAttribute.Repository repository;
    private final Item.Repository items;

    public ItemVariantAttributeHandler(Lookups lookups, ItemVariantAttribute.Repository repository, Item.Repository items) {
        super(lookups);
        this.repository = repository;
        this.items = items;
    }

    @Override public MasterType type() { return MasterType.ITEM_VARIANT_ATTRIBUTE; }
    @Override public Class<Requests.ItemVariantAttributeRequest> requestType() { return Requests.ItemVariantAttributeRequest.class; }
    @Override public ItemVariantAttribute.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("itemCode", "Item", MasterType.ITEM, null).fixed(),
                FieldSpec.text("attributeCode", "Attribute", true, "COLOR, SIZE, FLAVOR, SCENT, MATERIAL ...").fixed(),
                FieldSpec.text("attributeValue", "Value", true, null));
    }

    @Override
    public ItemVariantAttribute create(String tenantId, Requests.ItemVariantAttributeRequest r) {
        Item item = lookups.require(items, tenantId, r.itemCode(), MasterType.ITEM, "itemCode");
        if (repository.findByTenantIdAndItemIdAndAttributeCode(tenantId, item.getId(), r.attributeCode()).isPresent()) {
            throw new ApiException.Conflict("ATTRIBUTE_EXISTS", "Item " + item.getCode() + " already has " + r.attributeCode() + "; change its value instead");
        }
        ItemVariantAttribute a = new ItemVariantAttribute(tenantId);
        a.update(item.getId(), r.attributeCode(), r.attributeValue().trim());
        return a;
    }

    @Override
    public void apply(ItemVariantAttribute a, Requests.ItemVariantAttributeRequest r) {
        Item item = lookups.require(items, a.getTenantId(), r.itemCode(), MasterType.ITEM, "itemCode");
        a.update(item.getId(), r.attributeCode(), r.attributeValue().trim());
    }

    @Override
    protected void describe(ItemVariantAttribute a, Map<String, Object> v) {
        v.put("itemCode", lookups.code(items, a.getItemId()));
        v.put("attributeCode", a.getAttributeCode());
        v.put("attributeValue", a.getAttributeValue());
    }

    @Override
    public List<GovernedEntity> parents(ItemVariantAttribute a) {
        return List.of(items.findById(a.getItemId()).orElseThrow());
    }

    @Override
    public String summary(ItemVariantAttribute a) {
        return lookups.code(items, a.getItemId()) + " " + a.getAttributeCode() + " = " + a.getAttributeValue();
    }
}
