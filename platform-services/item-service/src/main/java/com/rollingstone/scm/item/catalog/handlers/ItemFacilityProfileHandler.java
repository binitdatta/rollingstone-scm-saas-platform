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
 * How one facility handles an item for one stock owner (a legal entity: the company that owns the stock there). The
 * facility and the owner are checked with enterprise-service, the pick unit with reference-data-service. The storage
 * class must suit the item's temperature profile: a frozen item in an ambient zone is lost stock.
 */
@Component
public class ItemFacilityProfileHandler extends DetailHandler<ItemFacilityProfile, Requests.ItemFacilityProfileRequest> {

    private final ItemFacilityProfile.Repository repository;
    private final Item.Repository items;
    private final TemperatureProfile.Repository temperatures;
    private final OwnerServices owners;

    public ItemFacilityProfileHandler(Lookups lookups, ItemFacilityProfile.Repository repository, Item.Repository items,
                                      TemperatureProfile.Repository temperatures, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.items = items;
        this.temperatures = temperatures;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.ITEM_FACILITY_PROFILE; }
    @Override public Class<Requests.ItemFacilityProfileRequest> requestType() { return Requests.ItemFacilityProfileRequest.class; }
    @Override public ItemFacilityProfile.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("itemCode", "Item", MasterType.ITEM, null).fixed(),
                FieldSpec.text("facilityCode", "Facility", true, "From enterprise-service, e.g. DC-CHI").fixed(),
                FieldSpec.text("inventoryOwnerCode", "Stock owner (legal entity)", true, "From enterprise-service, e.g. ACME-US").fixed(),
                FieldSpec.decimal("minPickQuantity", "Min pick quantity", false, "In base units"),
                FieldSpec.decimal("maxPickQuantity", "Max pick quantity", false, "In base units; at least the minimum"),
                FieldSpec.text("preferredPickUomCode", "Preferred pick unit", false, "Unit of measure from reference data"),
                FieldSpec.options("storageClass", "Storage class", Rules.STORAGE_CLASSES, "Must suit the temperature profile").optional());
    }

    @Override
    public ItemFacilityProfile create(String tenantId, Requests.ItemFacilityProfileRequest r) {
        Item item = lookups.require(items, tenantId, r.itemCode(), MasterType.ITEM, "itemCode");
        if (repository.findByTenantIdAndItemIdAndFacilityRefAndInventoryOwnerRef(tenantId, item.getId(), r.facilityCode(), r.inventoryOwnerCode()).isPresent()) {
            throw new ApiException.Conflict("PROFILE_EXISTS", item.getCode() + " already has settings at " + r.facilityCode() + " for owner "
                    + r.inventoryOwnerCode() + "; change those");
        }
        ItemFacilityProfile p = new ItemFacilityProfile(tenantId);
        fill(p, item, r);
        return p;
    }

    @Override
    public void apply(ItemFacilityProfile p, Requests.ItemFacilityProfileRequest r) {
        fill(p, lookups.require(items, p.getTenantId(), r.itemCode(), MasterType.ITEM, "itemCode"), r);
    }

    private void fill(ItemFacilityProfile p, Item item, Requests.ItemFacilityProfileRequest r) {
        if (r.minPickQuantity() != null && r.maxPickQuantity() != null && r.minPickQuantity().compareTo(r.maxPickQuantity()) > 0) {
            throw new ApiException.BusinessRule("PICK_RANGE_INVALID", "minPickQuantity (" + Rules.plain(r.minPickQuantity())
                    + ") is above maxPickQuantity (" + Rules.plain(r.maxPickQuantity()) + ")");
        }
        String storage = r.storageClass() == null || r.storageClass().isBlank() ? null : Rules.oneOf(r.storageClass(), Rules.STORAGE_CLASSES, "storageClass");
        String required = requiredStorage(item.getTemperatureProfileId() == null ? null
                : temperatures.findById(item.getTemperatureProfileId()).map(TemperatureProfile::getMaximumC).orElse(null));
        if (storage != null && required != null && !required.equals(storage)) {
            throw new ApiException.BusinessRule("TEMPERATURE_STORAGE_MISMATCH", item.getCode() + " must be kept " + required
                    + " (temperature profile " + lookups.code(temperatures, item.getTemperatureProfileId()) + "), not " + storage);
        }
        String pickUom = blankToNull(r.preferredPickUomCode());
        List<Ref> check = new ArrayList<>();
        if (p.getId() == null) {
            check.add(Ref.facility(r.facilityCode(), "facilityCode"));
            check.add(Ref.legalEntity(r.inventoryOwnerCode(), "inventoryOwnerCode"));
        }
        if (pickUom != null && !pickUom.equals(p.getPreferredPickUomRef())) {
            check.add(Ref.uom(pickUom, "preferredPickUomCode"));
        }
        owners.requireActive(p.getTenantId(), check);
        p.update(item.getId(), r.facilityCode(), r.inventoryOwnerCode(), scale6(r.minPickQuantity()), scale6(r.maxPickQuantity()), pickUom, storage);
    }

    /** FROZEN for a profile that stays below 0 °C, CHILLED up to 10 °C, otherwise no constraint. */
    public static String requiredStorage(BigDecimal maximumC) {
        if (maximumC == null) {
            return null;
        }
        return maximumC.signum() < 0 ? "FROZEN" : maximumC.compareTo(BigDecimal.TEN) <= 0 ? "CHILLED" : null;
    }

    private static BigDecimal scale6(BigDecimal d) {
        return d == null ? null : d.setScale(6, java.math.RoundingMode.UNNECESSARY);
    }

    @Override
    protected void describe(ItemFacilityProfile p, Map<String, Object> v) {
        v.put("itemCode", lookups.code(items, p.getItemId()));
        v.put("facilityCode", p.getFacilityRef());
        v.put("inventoryOwnerCode", p.getInventoryOwnerRef());
        v.put("minPickQuantity", Rules.num(p.getMinPickQuantity()));
        v.put("maxPickQuantity", Rules.num(p.getMaxPickQuantity()));
        v.put("preferredPickUomCode", p.getPreferredPickUomRef());
        v.put("storageClass", p.getStorageClass());
    }

    @Override
    public List<GovernedEntity> parents(ItemFacilityProfile p) {
        return List.of(items.findById(p.getItemId()).orElseThrow());
    }

    @Override
    public String summary(ItemFacilityProfile p) {
        return lookups.code(items, p.getItemId()) + " at " + p.getFacilityRef() + " for " + p.getInventoryOwnerRef();
    }
}
