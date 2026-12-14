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
 * The customs tariff (HS) code of an item when imported into one country, for a period. Periods of the same item and
 * country may not overlap: on any day exactly one code applies. Countries are checked with reference-data-service.
 */
@Component
public class ItemTradeClassificationHandler extends DetailHandler<ItemTradeClassification, Requests.ItemTradeClassificationRequest> {

    private final ItemTradeClassification.Repository repository;
    private final Item.Repository items;
    private final OwnerServices owners;

    public ItemTradeClassificationHandler(Lookups lookups, ItemTradeClassification.Repository repository, Item.Repository items, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.items = items;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.ITEM_TRADE_CLASSIFICATION; }
    @Override public Class<Requests.ItemTradeClassificationRequest> requestType() { return Requests.ItemTradeClassificationRequest.class; }
    @Override public ItemTradeClassification.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("itemCode", "Item", MasterType.ITEM, null).fixed(),
                FieldSpec.text("countryCode", "Importing country", true, "ISO alpha-2, e.g. US").fixed(),
                FieldSpec.text("tariffCode", "Tariff (HS) code", true, "6, 8 or 10 digits without dots, e.g. 3208100000").locked(),
                FieldSpec.text("originCountryCode", "Country of origin", false, "Where the goods were made"),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null).fixed(),
                FieldSpec.of("validTo", "Valid until (exclusive)", "DATE", false, "Empty = open-ended"));
    }

    @Override
    public ItemTradeClassification create(String tenantId, Requests.ItemTradeClassificationRequest r) {
        ItemTradeClassification c = new ItemTradeClassification(tenantId);
        fill(c, r);
        return c;
    }

    @Override
    public void apply(ItemTradeClassification c, Requests.ItemTradeClassificationRequest r) {
        fill(c, r);
    }

    private void fill(ItemTradeClassification c, Requests.ItemTradeClassificationRequest r) {
        Item item = lookups.require(items, c.getTenantId(), r.itemCode(), MasterType.ITEM, "itemCode");
        Rules.period(r.validFrom(), r.validTo());
        for (ItemTradeClassification o : repository.findByTenantIdAndItemIdAndCountryCode(c.getTenantId(), item.getId(), r.countryCode())) {
            if ((c.getId() == null || !o.getId().equals(c.getId())) && Rules.live(o)
                    && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo())) {
                throw new ApiException.Conflict("PERIOD_OVERLAP", item.getCode() + " already has tariff code " + o.getTariffCode() + " in "
                        + r.countryCode() + " from " + o.getValidFrom() + (o.getValidTo() == null ? " (open-ended)" : " until " + o.getValidTo())
                        + "; end that period first");
            }
        }
        String origin = blankToNull(r.originCountryCode());
        List<Ref> check = new ArrayList<>();
        if (!r.countryCode().equals(c.getCountryCode())) {
            check.add(Ref.country(r.countryCode(), "countryCode"));
        }
        if (origin != null && !origin.equals(c.getOriginCountryCode())) {
            check.add(Ref.country(origin, "originCountryCode"));
        }
        owners.requireActive(c.getTenantId(), check);
        c.update(item.getId(), r.countryCode(), r.tariffCode(), origin, r.validFrom(), r.validTo());
    }

    @Override
    protected void describe(ItemTradeClassification c, Map<String, Object> v) {
        v.put("itemCode", lookups.code(items, c.getItemId()));
        v.put("countryCode", c.getCountryCode());
        v.put("tariffCode", c.getTariffCode());
        v.put("originCountryCode", c.getOriginCountryCode());
        v.put("validFrom", c.getValidFrom());
        v.put("validTo", c.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(ItemTradeClassification c) {
        return List.of(items.findById(c.getItemId()).orElseThrow());
    }

    @Override
    public String summary(ItemTradeClassification c) {
        return lookups.code(items, c.getItemId()) + " " + c.getCountryCode() + " " + c.getTariffCode() + " from " + c.getValidFrom();
    }
}
