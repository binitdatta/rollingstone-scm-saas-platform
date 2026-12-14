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
 * A packaging level of an item: how many base units it holds, its outside dimensions and weights. The levels of an
 * item form a ladder EACH (always 1) &lt; INNER &lt; CASE &lt; PALLET: every level holds more than, and a whole number
 * of, each level below it, and cannot be lighter or smaller than what it contains. OTHER levels are not checked.
 * Level and quantity are locked while ACTIVE: stock and open orders are counted in them.
 */
@Component
public class ItemPackagingHandler extends DetailHandler<ItemPackaging, Requests.ItemPackagingRequest> {

    private final ItemPackaging.Repository repository;
    private final Item.Repository items;
    private final ItemBarcode.Repository barcodes;

    public ItemPackagingHandler(Lookups lookups, ItemPackaging.Repository repository, Item.Repository items, ItemBarcode.Repository barcodes) {
        super(lookups);
        this.repository = repository;
        this.items = items;
        this.barcodes = barcodes;
    }

    @Override public MasterType type() { return MasterType.ITEM_PACKAGING; }
    @Override public Class<Requests.ItemPackagingRequest> requestType() { return Requests.ItemPackagingRequest.class; }
    @Override public ItemPackaging.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("itemCode", "Item", MasterType.ITEM, null).fixed(),
                FieldSpec.text("packageCode", "Package code", true, "Unique per item, e.g. EA, IP6, CS12, PL").fixed(),
                FieldSpec.options("packageLevel", "Level", List.of("EACH", "INNER", "CASE", "PALLET", "OTHER"), null).fixed(),
                FieldSpec.decimal("baseQuantity", "Base units per package", true, "EACH = 1; a case of 12 = 12").locked(),
                FieldSpec.decimal("lengthMm", "Length (mm)", false, "Give all three dimensions or none"),
                FieldSpec.decimal("widthMm", "Width (mm)", false, null),
                FieldSpec.decimal("heightMm", "Height (mm)", false, null),
                FieldSpec.decimal("grossWeightG", "Gross weight (g)", false, "Including packaging"),
                FieldSpec.decimal("netWeightG", "Net weight (g)", false, "Contents only; at most the gross weight"));
    }

    static int rank(ItemPackaging.Level l) {
        return switch (l) {
            case EACH -> 0;
            case INNER -> 1;
            case CASE -> 2;
            case PALLET -> 3;
            case OTHER -> -1;
        };
    }

    @Override
    public ItemPackaging create(String tenantId, Requests.ItemPackagingRequest r) {
        Item item = lookups.require(items, tenantId, r.itemCode(), MasterType.ITEM, "itemCode");
        if (repository.findByTenantIdAndItemIdAndPackageCode(tenantId, item.getId(), r.packageCode()).isPresent()) {
            throw new ApiException.Conflict("PACKAGE_CODE_EXISTS", "Item " + item.getCode() + " already has a package " + r.packageCode()
                    + " (an archived one keeps its code)");
        }
        ItemPackaging p = new ItemPackaging(tenantId);
        fill(p, item, r);
        return p;
    }

    @Override
    public void apply(ItemPackaging p, Requests.ItemPackagingRequest r) {
        fill(p, lookups.require(items, p.getTenantId(), r.itemCode(), MasterType.ITEM, "itemCode"), r);
    }

    private void fill(ItemPackaging p, Item item, Requests.ItemPackagingRequest r) {
        ItemPackaging.Level level = ItemPackaging.Level.valueOf(r.packageLevel());
        BigDecimal qty = r.baseQuantity().setScale(6, java.math.RoundingMode.UNNECESSARY);
        if (level == ItemPackaging.Level.EACH && qty.compareTo(BigDecimal.ONE) != 0) {
            throw new ApiException.BusinessRule("EACH_QUANTITY_ONE", "An EACH is one base unit: baseQuantity must be 1");
        }
        int dims = (r.lengthMm() == null ? 0 : 1) + (r.widthMm() == null ? 0 : 1) + (r.heightMm() == null ? 0 : 1);
        if (dims != 0 && dims != 3) {
            throw new ApiException.BusinessRule("DIMENSIONS_INCOMPLETE", "Give length, width and height together (or none)");
        }
        if (r.netWeightG() != null && r.grossWeightG() == null) {
            throw new ApiException.BusinessRule("GROSS_WEIGHT_REQUIRED", "A net weight needs the gross weight too");
        }
        if (r.netWeightG() != null && r.netWeightG().compareTo(r.grossWeightG()) > 0) {
            throw new ApiException.BusinessRule("NET_ABOVE_GROSS", "netWeightG (" + Rules.plain(r.netWeightG()) + ") cannot exceed grossWeightG ("
                    + Rules.plain(r.grossWeightG()) + "): the packaging itself weighs something");
        }
        p.update(item.getId(), r.packageCode(), level, qty, scale3(r.lengthMm()), scale3(r.widthMm()), scale3(r.heightMm()),
                scale3(r.grossWeightG()), scale3(r.netWeightG()));
        for (ItemPackaging o : repository.findByTenantIdAndItemId(item.getTenantId(), item.getId())) {
            if (o == p || (p.getId() != null && o.getId().equals(p.getId())) || !Rules.live(o)) {
                continue;
            }
            if (level == ItemPackaging.Level.EACH && o.getPackageLevel() == ItemPackaging.Level.EACH) {
                throw new ApiException.Conflict("EACH_EXISTS", "Item " + item.getCode() + " already has an EACH level (" + o.getPackageCode() + ")");
            }
            String problem = ladder(p, o);
            if (problem != null) {
                throw new ApiException.BusinessRule(problem.substring(0, problem.indexOf(':')), problem.substring(problem.indexOf(':') + 2));
            }
        }
    }

    /** "CODE: message" when the two levels contradict each other, null when they fit (or are not comparable). */
    static String ladder(ItemPackaging a, ItemPackaging b) {
        int ra = rank(a.getPackageLevel());
        int rb = rank(b.getPackageLevel());
        if (ra < 0 || rb < 0 || ra == rb) {
            return null;
        }
        ItemPackaging outer = ra > rb ? a : b;
        ItemPackaging inner = ra > rb ? b : a;
        String o = outer.getPackageCode() + " (" + outer.getPackageLevel() + " of " + Rules.plain(outer.getBaseQuantity()) + ")";
        String i = inner.getPackageCode() + " (" + inner.getPackageLevel() + " of " + Rules.plain(inner.getBaseQuantity()) + ")";
        if (outer.getBaseQuantity().compareTo(inner.getBaseQuantity()) <= 0 || !Rules.wholeMultiple(outer.getBaseQuantity(), inner.getBaseQuantity())) {
            return "PACKAGING_LADDER: " + o + " must hold more than, and a whole number of, " + i;
        }
        BigDecimal count = outer.getBaseQuantity().divide(inner.getBaseQuantity(), 0, java.math.RoundingMode.UNNECESSARY);
        if (outer.getGrossWeightG() != null && inner.getGrossWeightG() != null
                && outer.getGrossWeightG().compareTo(inner.getGrossWeightG().multiply(count)) < 0) {
            return "PACKAGING_LIGHTER_THAN_CONTENTS: " + o + " weighs " + Rules.plain(outer.getGrossWeightG()) + " g but holds " + count
                    + " x " + i + " = " + Rules.plain(inner.getGrossWeightG().multiply(count)) + " g";
        }
        BigDecimal vo = volume(outer);
        BigDecimal vi = volume(inner);
        if (vo != null && vi != null && vo.compareTo(vi.multiply(count)) < 0) {
            return "PACKAGING_SMALLER_THAN_CONTENTS: " + o + " is " + Rules.plain(vo.movePointLeft(3)) + " cm3 but holds " + count + " x " + i
                    + " = " + Rules.plain(vi.multiply(count).movePointLeft(3)) + " cm3";
        }
        return null;
    }

    /** Outside volume in mm3, null without dimensions. */
    public static BigDecimal volume(ItemPackaging p) {
        return p.getLengthMm() == null || p.getWidthMm() == null || p.getHeightMm() == null ? null
                : p.getLengthMm().multiply(p.getWidthMm()).multiply(p.getHeightMm());
    }

    private static BigDecimal scale3(BigDecimal d) {
        return d == null ? null : d.setScale(3, java.math.RoundingMode.UNNECESSARY);
    }

    @Override
    protected void describe(ItemPackaging p, Map<String, Object> v) {
        v.put("itemCode", lookups.code(items, p.getItemId()));
        v.put("packageCode", p.getPackageCode());
        v.put("packageLevel", p.getPackageLevel() == null ? null : p.getPackageLevel().name());
        v.put("baseQuantity", Rules.num(p.getBaseQuantity()));
        v.put("lengthMm", Rules.num(p.getLengthMm()));
        v.put("widthMm", Rules.num(p.getWidthMm()));
        v.put("heightMm", Rules.num(p.getHeightMm()));
        v.put("grossWeightG", Rules.num(p.getGrossWeightG()));
        v.put("netWeightG", Rules.num(p.getNetWeightG()));
    }

    @Override
    public List<GovernedEntity> parents(ItemPackaging p) {
        return List.of(items.findById(p.getItemId()).orElseThrow());
    }

    @Override
    public long activeDependents(ItemPackaging p) {
        return barcodes.countByTenantIdAndPackagingIdAndLifecycleStatus(p.getTenantId(), p.getId(), Lifecycle.ACTIVE);
    }

    @Override
    public String summary(ItemPackaging p) {
        return lookups.code(items, p.getItemId()) + " " + p.getPackageCode() + " (" + p.getPackageLevel() + " of " + Rules.plain(p.getBaseQuantity()) + ")";
    }
}
