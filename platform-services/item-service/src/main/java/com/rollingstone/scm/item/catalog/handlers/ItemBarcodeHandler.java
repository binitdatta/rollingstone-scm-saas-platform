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
 * A barcode on one packaging level. GTIN-8/12/13/14 are checked for length and GS1 check digit (a mistyped barcode
 * would make the scanner find nothing, or worse, another item). A barcode is unique in the tenant, archived ones
 * included, and is a fact once recorded: to correct one, deactivate it and record the right one.
 */
@Component
public class ItemBarcodeHandler extends DetailHandler<ItemBarcode, Requests.ItemBarcodeRequest> {

    private final ItemBarcode.Repository repository;
    private final Item.Repository items;
    private final ItemPackaging.Repository packagings;

    public ItemBarcodeHandler(Lookups lookups, ItemBarcode.Repository repository, Item.Repository items, ItemPackaging.Repository packagings) {
        super(lookups);
        this.repository = repository;
        this.items = items;
        this.packagings = packagings;
    }

    @Override public MasterType type() { return MasterType.ITEM_BARCODE; }
    @Override public Class<Requests.ItemBarcodeRequest> requestType() { return Requests.ItemBarcodeRequest.class; }
    @Override public ItemBarcode.Repository repository() { return repository; }
    @Override public boolean updatable() { return false; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("itemCode", "Item", MasterType.ITEM, null).fixed(),
                FieldSpec.text("packageCode", "Package code", true, "The packaging level the barcode is printed on, e.g. EA or CS12").fixed(),
                FieldSpec.text("barcode", "Barcode", true, "Digits for GTINs, including the check digit").fixed(),
                FieldSpec.options("symbology", "Symbology", List.of("GTIN8", "GTIN12", "GTIN13", "GTIN14", "CODE128", "OTHER"),
                        "GTIN12 = UPC-A, GTIN13 = EAN-13, GTIN14 = case code").fixed());
    }

    @Override
    public ItemBarcode create(String tenantId, Requests.ItemBarcodeRequest r) {
        ItemPackaging p = packaging(tenantId, r.itemCode(), r.packageCode());
        int length = Rules.gtinLength(r.symbology());
        if (length > 0 && !Rules.gtinValid(r.barcode(), length)) {
            throw new ApiException.BusinessRule("INVALID_BARCODE", r.symbology() + " needs " + length + " digits with a valid GS1 check digit; '"
                    + r.barcode() + "' " + (r.barcode().length() != length || !r.barcode().chars().allMatch(Character::isDigit)
                    ? "has " + r.barcode().length() + " characters" : "has a wrong check digit"));
        }
        repository.findByTenantIdAndBarcode(tenantId, r.barcode()).ifPresent(other -> {
            ItemPackaging op = packagings.findById(other.getPackagingId()).orElseThrow();
            throw new ApiException.Conflict("BARCODE_IN_USE", "Barcode " + r.barcode() + " is already on " + lookups.code(items, op.getItemId())
                    + " " + op.getPackageCode() + " (" + other.getLifecycleStatus() + "); a barcode identifies exactly one package");
        });
        ItemBarcode b = new ItemBarcode(tenantId);
        b.update(p.getId(), r.barcode(), ItemBarcode.Symbology.valueOf(r.symbology()));
        return b;
    }

    ItemPackaging packaging(String tenantId, String itemCode, String packageCode) {
        Item item = lookups.require(items, tenantId, itemCode, MasterType.ITEM, "itemCode");
        ItemPackaging p = packagings.findByTenantIdAndItemIdAndPackageCode(tenantId, item.getId(), packageCode).orElse(null);
        if (p == null || p.getLifecycleStatus() == Lifecycle.ARCHIVED) {
            throw new ApiException.BusinessRule(p == null ? "UNKNOWN_REFERENCE" : "REFERENCE_ARCHIVED",
                    "packageCode: item " + item.getCode() + " has no " + (p == null ? "" : "live ") + "package '" + packageCode + "'");
        }
        return p;
    }

    @Override
    public void apply(ItemBarcode b, Requests.ItemBarcodeRequest r) {
        throw new ApiException.BusinessRule("NOT_UPDATABLE", "A barcode is a fact once recorded; deactivate it and record the correct one");
    }

    @Override
    protected void describe(ItemBarcode b, Map<String, Object> v) {
        ItemPackaging p = packagings.findById(b.getPackagingId()).orElse(null);
        v.put("itemCode", p == null ? null : lookups.code(items, p.getItemId()));
        v.put("packageCode", p == null ? null : p.getPackageCode());
        v.put("barcode", b.getBarcode());
        v.put("symbology", b.getSymbology() == null ? null : b.getSymbology().name());
    }

    @Override
    public List<GovernedEntity> parents(ItemBarcode b) {
        return List.of(packagings.findById(b.getPackagingId()).orElseThrow());
    }

    @Override
    public String summary(ItemBarcode b) {
        ItemPackaging p = packagings.findById(b.getPackagingId()).orElse(null);
        return b.getSymbology() + " " + b.getBarcode() + (p == null ? "" : " on " + lookups.code(items, p.getItemId()) + " " + p.getPackageCode());
    }
}
