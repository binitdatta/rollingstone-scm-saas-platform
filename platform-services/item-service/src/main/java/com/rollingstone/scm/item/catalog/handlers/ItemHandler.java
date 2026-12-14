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
 * A stock keeping unit. Its base unit of measure is checked with reference-data-service. Rules a warehouse relies on:
 * <ul>
 *   <li>FEFO (first expired, first out) needs a shelf life and lot control: expiry dates are tracked per lot;</li>
 *   <li>the minimum remaining shelf life at receipt cannot exceed the shelf life;</li>
 *   <li>product, base unit and the lot / serial / catch-weight tracking policy are locked while ACTIVE: stock on hand
 *       was counted under them;</li>
 *   <li>to become ACTIVE an item needs an EACH packaging level (a warehouse must be able to count one unit), and a
 *       dangerous good also a current safety data sheet (document type SDS).</li>
 * </ul>
 */
@Component
public class ItemHandler extends CodedHandler<Item, Requests.ItemRequest> {

    private final Item.Repository repository;
    private final Product.Repository products;
    private final HandlingProfile.Repository handling;
    private final TemperatureProfile.Repository temperatures;
    private final HazmatProfile.Repository hazmats;
    private final ItemPackaging.Repository packagings;
    private final ItemDocument.Repository documents;
    private final KitComponent.Repository kits;
    private final ItemSubstitution.Repository substitutions;
    private final AssortmentItem.Repository assortments;
    private final OwnerServices owners;
    private final java.time.Clock clock;

    public ItemHandler(Lookups lookups, Item.Repository repository, Product.Repository products, HandlingProfile.Repository handling,
                       TemperatureProfile.Repository temperatures, HazmatProfile.Repository hazmats, ItemPackaging.Repository packagings,
                       ItemDocument.Repository documents, KitComponent.Repository kits, ItemSubstitution.Repository substitutions,
                       AssortmentItem.Repository assortments, OwnerServices owners, java.time.Clock clock) {
        super(lookups);
        this.repository = repository;
        this.products = products;
        this.handling = handling;
        this.temperatures = temperatures;
        this.hazmats = hazmats;
        this.packagings = packagings;
        this.documents = documents;
        this.kits = kits;
        this.substitutions = substitutions;
        this.assortments = assortments;
        this.owners = owners;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.ITEM; }
    @Override public Class<Requests.ItemRequest> requestType() { return Requests.ItemRequest.class; }
    @Override public Item.Repository repository() { return repository; }
    @Override protected Item newEntity(String tenantId, String code) { return new Item(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.ref("productCode", "Product", MasterType.PRODUCT, "The product (style) this SKU is a variant of").locked(),
                FieldSpec.text("baseUomCode", "Base unit of measure", true, "Unit stock is counted in, from reference data: EA, KG, L ...").locked(),
                FieldSpec.ref("handlingProfileCode", "Handling profile", MasterType.HANDLING_PROFILE, null).optional(),
                FieldSpec.ref("temperatureProfileCode", "Temperature profile", MasterType.TEMPERATURE_PROFILE, null).optional(),
                FieldSpec.ref("hazmatProfileCode", "Hazmat profile", MasterType.HAZMAT_PROFILE, "Only for dangerous goods; they also need a safety data sheet").optional(),
                FieldSpec.bool("lotControlled", "Lot controlled", "Stock is tracked per production lot (recalls, expiry)").locked(),
                FieldSpec.bool("serialControlled", "Serial controlled", "Every unit has its own serial number").locked(),
                FieldSpec.bool("catchWeight", "Catch weight", "Units vary in weight; the actual weight is captured (meat, cheese)").locked(),
                FieldSpec.number("shelfLifeDays", "Shelf life (days)", false, "From production to expiry"),
                FieldSpec.number("minRemainingDays", "Min remaining days at receipt", false, "Refuse deliveries with less shelf life left"),
                FieldSpec.options("rotationMethod", "Rotation", List.of("FIFO", "FEFO", "LIFO"), "FEFO = first expired, first out").optional());
    }

    @Override
    protected void applyFields(Item i, Requests.ItemRequest r) {
        Product p = lookups.require(products, i.getTenantId(), r.productCode(), MasterType.PRODUCT, "productCode");
        String uom = r.baseUomCode().trim();
        Item.Rotation rotation = r.rotationMethod() == null || r.rotationMethod().isBlank() ? Item.Rotation.FIFO : Item.Rotation.valueOf(r.rotationMethod());
        boolean lot = Boolean.TRUE.equals(r.lotControlled());
        Integer shelf = r.shelfLifeDays();
        Integer minRemaining = r.minRemainingDays();
        if (rotation == Item.Rotation.FEFO && shelf == null) {
            throw new ApiException.BusinessRule("FEFO_NEEDS_SHELF_LIFE", "FEFO rotation picks the stock that expires first; give the item a shelfLifeDays");
        }
        if (rotation == Item.Rotation.FEFO && !lot) {
            throw new ApiException.BusinessRule("FEFO_NEEDS_LOT_CONTROL", "FEFO needs the expiry date of every lot, so the item must be lotControlled");
        }
        if (minRemaining != null && shelf == null) {
            throw new ApiException.BusinessRule("MIN_REMAINING_NEEDS_SHELF_LIFE", "minRemainingDays only makes sense with a shelfLifeDays");
        }
        if (minRemaining != null && minRemaining > shelf) {
            throw new ApiException.BusinessRule("MIN_REMAINING_EXCEEDS_SHELF_LIFE", "minRemainingDays (" + minRemaining
                    + ") cannot exceed the shelf life (" + shelf + " days): no delivery could ever be accepted");
        }
        if (!uom.equals(i.getBaseUomRef())) {
            owners.requireActive(i.getTenantId(), List.of(Ref.uom(uom, "baseUomCode")));
        }
        i.update(p.getId(), uom,
                optional(handling, i, r.handlingProfileCode(), MasterType.HANDLING_PROFILE, "handlingProfileCode"),
                optional(temperatures, i, r.temperatureProfileCode(), MasterType.TEMPERATURE_PROFILE, "temperatureProfileCode"),
                optional(hazmats, i, r.hazmatProfileCode(), MasterType.HAZMAT_PROFILE, "hazmatProfileCode"),
                lot, Boolean.TRUE.equals(r.serialControlled()), Boolean.TRUE.equals(r.catchWeight()), shelf, minRemaining, rotation);
    }

    private <X extends CodedEntity> Long optional(CodedRepository<X> repo, Item i, String code, MasterType type, String field) {
        return code == null || code.isBlank() ? null : lookups.require(repo, i.getTenantId(), code, type, field).getId();
    }

    @Override
    protected void describe(Item i, Map<String, Object> v) {
        v.put("productCode", lookups.code(products, i.getProductId()));
        v.put("baseUomCode", i.getBaseUomRef());
        v.put("handlingProfileCode", lookups.code(handling, i.getHandlingProfileId()));
        v.put("temperatureProfileCode", lookups.code(temperatures, i.getTemperatureProfileId()));
        v.put("hazmatProfileCode", lookups.code(hazmats, i.getHazmatProfileId()));
        v.put("lotControlled", i.getLotControlled());
        v.put("serialControlled", i.getSerialControlled());
        v.put("catchWeight", i.getCatchWeight());
        v.put("shelfLifeDays", i.getShelfLifeDays());
        v.put("minRemainingDays", i.getMinRemainingDays());
        v.put("rotationMethod", i.getRotationMethod() == null ? null : i.getRotationMethod().name());
    }

    @Override
    public List<GovernedEntity> parents(Item i) {
        List<GovernedEntity> l = new ArrayList<>();
        l.add(products.findById(i.getProductId()).orElseThrow());
        if (i.getHandlingProfileId() != null) l.add(handling.findById(i.getHandlingProfileId()).orElseThrow());
        if (i.getTemperatureProfileId() != null) l.add(temperatures.findById(i.getTemperatureProfileId()).orElseThrow());
        if (i.getHazmatProfileId() != null) l.add(hazmats.findById(i.getHazmatProfileId()).orElseThrow());
        return l;
    }

    @Override
    public void readyToActivate(Item i) {
        List<String> missing = new ArrayList<>();
        boolean each = packagings.findByTenantIdAndItemId(i.getTenantId(), i.getId()).stream()
                .anyMatch(p -> p.getPackageLevel() == ItemPackaging.Level.EACH && Rules.PENDING_OR_ACTIVE.contains(p.getLifecycleStatus()));
        if (!each) {
            missing.add("an EACH packaging level (base quantity 1), so a warehouse can count one unit");
        }
        if (i.getHazmatProfileId() != null) {
            java.time.LocalDate today = java.time.LocalDate.now(clock);
            boolean sds = documents.findByTenantIdAndItemId(i.getTenantId(), i.getId()).stream()
                    .anyMatch(d -> "SDS".equals(d.getDocumentType()) && Rules.PENDING_OR_ACTIVE.contains(d.getLifecycleStatus())
                            && (d.getExpiresOn() == null || d.getExpiresOn().isAfter(today)));
            if (!sds) {
                missing.add("a current safety data sheet (item document of type SDS), because it is a dangerous good");
            }
        }
        if (!missing.isEmpty()) {
            throw new ApiException.BusinessRule("ITEM_NOT_READY", "Item " + i.getCode() + " cannot become ACTIVE yet; it needs "
                    + String.join(" and ", missing));
        }
    }

    @Override
    public long activeDependents(Item i) {
        String t = i.getTenantId();
        return kits.countByTenantIdAndComponentItemIdAndLifecycleStatus(t, i.getId(), Lifecycle.ACTIVE)
                + substitutions.countByTenantIdAndSubstituteItemIdAndLifecycleStatus(t, i.getId(), Lifecycle.ACTIVE)
                + assortments.countByTenantIdAndItemIdAndLifecycleStatus(t, i.getId(), Lifecycle.ACTIVE);
    }
}
