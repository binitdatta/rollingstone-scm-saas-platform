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

/** An item listed in an assortment for a period. Periods of the same item in the same assortment may not overlap. */
@Component
public class AssortmentItemHandler extends DetailHandler<AssortmentItem, Requests.AssortmentItemRequest> {

    private final AssortmentItem.Repository repository;
    private final Assortment.Repository assortments;
    private final Item.Repository items;

    public AssortmentItemHandler(Lookups lookups, AssortmentItem.Repository repository, Assortment.Repository assortments, Item.Repository items) {
        super(lookups);
        this.repository = repository;
        this.assortments = assortments;
        this.items = items;
    }

    @Override public MasterType type() { return MasterType.ASSORTMENT_ITEM; }
    @Override public Class<Requests.AssortmentItemRequest> requestType() { return Requests.AssortmentItemRequest.class; }
    @Override public AssortmentItem.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("assortmentCode", "Assortment", MasterType.ASSORTMENT, null).fixed(),
                FieldSpec.ref("itemCode", "Item", MasterType.ITEM, null).fixed(),
                FieldSpec.of("validFrom", "Listed from", "DATE", true, null).fixed(),
                FieldSpec.of("validTo", "Listed until (exclusive)", "DATE", false, "Empty = until further notice"));
    }

    @Override
    public AssortmentItem create(String tenantId, Requests.AssortmentItemRequest r) {
        AssortmentItem a = new AssortmentItem(tenantId);
        fill(a, r);
        return a;
    }

    @Override
    public void apply(AssortmentItem a, Requests.AssortmentItemRequest r) {
        fill(a, r);
    }

    private void fill(AssortmentItem a, Requests.AssortmentItemRequest r) {
        Assortment as = lookups.require(assortments, a.getTenantId(), r.assortmentCode(), MasterType.ASSORTMENT, "assortmentCode");
        Item item = lookups.require(items, a.getTenantId(), r.itemCode(), MasterType.ITEM, "itemCode");
        Rules.period(r.validFrom(), r.validTo());
        for (AssortmentItem o : repository.findByTenantIdAndAssortmentIdAndItemId(a.getTenantId(), as.getId(), item.getId())) {
            if ((a.getId() == null || !o.getId().equals(a.getId())) && Rules.live(o)
                    && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo())) {
                throw new ApiException.Conflict("PERIOD_OVERLAP", item.getCode() + " is already in " + as.getCode() + " from " + o.getValidFrom()
                        + (o.getValidTo() == null ? " (open-ended)" : " until " + o.getValidTo()));
            }
        }
        a.update(as.getId(), item.getId(), r.validFrom(), r.validTo());
    }

    @Override
    protected void describe(AssortmentItem a, Map<String, Object> v) {
        v.put("assortmentCode", lookups.code(assortments, a.getAssortmentId()));
        v.put("itemCode", lookups.code(items, a.getItemId()));
        v.put("validFrom", a.getValidFrom());
        v.put("validTo", a.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(AssortmentItem a) {
        return List.of(assortments.findById(a.getAssortmentId()).orElseThrow(), items.findById(a.getItemId()).orElseThrow());
    }

    @Override
    public String summary(AssortmentItem a) {
        return lookups.code(assortments, a.getAssortmentId()) + " lists " + lookups.code(items, a.getItemId()) + " from " + a.getValidFrom();
    }
}
