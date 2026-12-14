package com.rollingstone.scm.supplier.catalog.handlers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.supplier.catalog.CodedHandler;
import com.rollingstone.scm.supplier.catalog.DetailHandler;
import com.rollingstone.scm.supplier.catalog.FieldSpec;
import com.rollingstone.scm.supplier.catalog.Lookups;
import com.rollingstone.scm.supplier.catalog.MasterType;
import com.rollingstone.scm.supplier.catalog.Requests;
import com.rollingstone.scm.supplier.common.error.ApiException;
import com.rollingstone.scm.supplier.model.*;
import com.rollingstone.scm.supplier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.supplier.remote.OwnerServices;
import com.rollingstone.scm.supplier.remote.OwnerServices.Ref;

/**
 * A sourcing relationship: an item of the tenant's item master that this supplier sells, under the supplier's own
 * SKU, in a purchase unit. The purchase unit is either one of the item's ACTIVE packaging levels - then it must hold
 * exactly the base units item-service says (CS24 = 24 EA) - or a unit from reference data (KG for bulk). The
 * order minimum is a whole number of order multiples. Approval makes the source "approved" and needs a QUALIFIED
 * supplier; deactivation withdraws the approval.
 */
@Component
public class SupplierItemHandler extends DetailHandler<SupplierItem, Requests.SupplierItemRequest> {

    private final SupplierItem.Repository repository;
    private final SupplierRefs refs;
    private final SupplierItemSite.Repository itemSites;
    private final SupplierItemPrice.Repository prices;
    private final OwnerServices owners;

    public SupplierItemHandler(Lookups lookups, SupplierItem.Repository repository, SupplierRefs refs, SupplierItemSite.Repository itemSites,
                               SupplierItemPrice.Repository prices, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.itemSites = itemSites;
        this.prices = prices;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_ITEM; }
    @Override public Class<Requests.SupplierItemRequest> requestType() { return Requests.SupplierItemRequest.class; }
    @Override public SupplierItem.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.text("itemCode", "Item", true, "From the item master, e.g. COLA-330-CAN").fixed(),
                FieldSpec.text("supplierSku", "Supplier's SKU", true, "The supplier's own part number").fixed(),
                FieldSpec.text("purchaseUomCode", "Purchase unit", true, "A packaging level of the item (CS24) or a unit (KG)").locked(),
                FieldSpec.decimal("baseUnitsPerPurchaseUom", "Base units per purchase unit", true, "CS24 = 24").locked(),
                FieldSpec.decimal("minimumOrderQty", "Minimum order (purchase units)", false, "Default 1"),
                FieldSpec.decimal("orderMultiple", "Order multiple (purchase units)", false, "Default 1"));
    }

    @Override
    public SupplierItem create(String tenantId, Requests.SupplierItemRequest r) {
        SupplierItem i = new SupplierItem(tenantId);
        i.approve(false);
        fill(i, r);
        return i;
    }

    @Override
    public void apply(SupplierItem i, Requests.SupplierItemRequest r) {
        fill(i, r);
    }

    private void fill(SupplierItem i, Requests.SupplierItemRequest r) {
        Supplier s = refs.supplier(i.getTenantId(), r.supplierCode());
        String sku = r.supplierSku().trim();
        repository.findByTenantIdAndSupplierIdAndSupplierSku(i.getTenantId(), s.getId(), sku).filter(o -> !o.getId().equals(i.getId()))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("SUPPLIER_SKU_EXISTS", s.getCode() + " already uses SKU " + sku + " for " + o.getItemRef());
                });
        repository.findByTenantIdAndSupplierIdAndItemRefAndPurchaseUomRef(i.getTenantId(), s.getId(), r.itemCode(), r.purchaseUomCode())
                .filter(o -> !o.getId().equals(i.getId()))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("SOURCE_EXISTS", s.getCode() + " already sells " + r.itemCode() + " per " + r.purchaseUomCode()
                            + " (SKU " + o.getSupplierSku() + ")");
                });
        BigDecimal moq = r.minimumOrderQty() == null ? BigDecimal.ONE : r.minimumOrderQty();
        BigDecimal multiple = r.orderMultiple() == null ? BigDecimal.ONE : r.orderMultiple();
        if (!Rules.wholeMultiple(moq, multiple)) {
            throw new ApiException.BusinessRule("MOQ_NOT_MULTIPLE", "The minimum order (" + Rules.plain(moq) + ") must be a whole number of order multiples ("
                    + Rules.plain(multiple) + "), or no order could ever meet both");
        }
        boolean itemChanged = !r.itemCode().equals(i.getItemRef());
        boolean unitChanged = itemChanged || !r.purchaseUomCode().equals(i.getPurchaseUomRef())
                || i.getBaseUnitsPerPurchaseUom() == null || r.baseUnitsPerPurchaseUom().compareTo(i.getBaseUnitsPerPurchaseUom()) != 0;
        if (itemChanged) {
            owners.requireActive(i.getTenantId(), List.of(Ref.item(r.itemCode(), "itemCode")));
        }
        if (unitChanged) {
            checkPurchaseUnit(i.getTenantId(), r);
        }
        i.update(s.getId(), r.itemCode(), sku, r.purchaseUomCode(), r.baseUnitsPerPurchaseUom(), moq, multiple);
    }

    /** CS24 must hold what item-service says; the item's base unit is 1; anything else must be a unit in reference data. */
    private void checkPurchaseUnit(String tenantId, Requests.SupplierItemRequest r) {
        owners.itemUnits(tenantId, r.itemCode()).ifPresent(units -> {
            BigDecimal factor = r.baseUnitsPerPurchaseUom();
            BigDecimal expected = units.activePackaging().get(r.purchaseUomCode());
            if (expected == null && r.purchaseUomCode().equals(units.baseUomCode())) {
                expected = BigDecimal.ONE;
            }
            if (expected != null) {
                if (expected.compareTo(factor) != 0) {
                    throw new ApiException.BusinessRule("PURCHASE_UNIT_MISMATCH", "In the item master one " + r.purchaseUomCode() + " of " + r.itemCode()
                            + " holds " + Rules.plain(expected) + " " + units.baseUomCode() + ", not " + Rules.plain(factor));
                }
                return;
            }
            owners.requireActive(tenantId, List.of(Ref.uom(r.purchaseUomCode(), "purchaseUomCode")));
        });
    }

    @Override
    public void readyToActivate(SupplierItem i) {
        Supplier s = refs.supplierById(i.getSupplierId());
        if (s.getQualificationStatus() != Supplier.Qualification.QUALIFIED) {
            throw new ApiException.BusinessRule("SUPPLIER_NOT_QUALIFIED", "Supplier " + s.getCode() + " is " + s.getQualificationStatus()
                    + "; only QUALIFIED suppliers become approved sources");
        }
    }

    @Override
    public void onActivated(SupplierItem i, String who, Instant now, String comment, boolean reactivation) {
        i.approve(true);
    }

    @Override
    public void onDeactivated(SupplierItem i, String who, Instant now) {
        i.approve(false);
    }

    @Override
    public long activeDependents(SupplierItem i) {
        return itemSites.countByTenantIdAndSupplierItemIdAndLifecycleStatus(i.getTenantId(), i.getId(), Lifecycle.ACTIVE)
                + prices.countByTenantIdAndSupplierItemIdAndLifecycleStatus(i.getTenantId(), i.getId(), Lifecycle.ACTIVE);
    }

    @Override
    protected void describe(SupplierItem i, Map<String, Object> v) {
        v.put("supplierCode", refs.supplierCode(i.getSupplierId()));
        v.put("itemCode", i.getItemRef());
        v.put("supplierSku", i.getSupplierSku());
        v.put("purchaseUomCode", i.getPurchaseUomRef());
        v.put("baseUnitsPerPurchaseUom", Rules.num(i.getBaseUnitsPerPurchaseUom()));
        v.put("minimumOrderQty", Rules.num(i.getMinimumOrderQty()));
        v.put("orderMultiple", Rules.num(i.getOrderMultiple()));
        v.put("approved", i.getApproved());
    }

    @Override
    public List<GovernedEntity> parents(SupplierItem i) {
        return List.of(refs.supplierById(i.getSupplierId()));
    }

    @Override
    public String summary(SupplierItem i) {
        return refs.supplierCode(i.getSupplierId()) + " " + i.getSupplierSku() + " = " + i.getItemRef() + " per " + i.getPurchaseUomRef();
    }
}
