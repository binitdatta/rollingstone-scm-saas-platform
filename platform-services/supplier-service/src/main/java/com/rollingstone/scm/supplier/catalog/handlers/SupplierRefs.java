package com.rollingstone.scm.supplier.catalog.handlers;

import java.util.Locale;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.supplier.catalog.Lookups;
import com.rollingstone.scm.supplier.catalog.MasterType;
import com.rollingstone.scm.supplier.common.error.ApiException;
import com.rollingstone.scm.supplier.model.GovernedEntity;
import com.rollingstone.scm.supplier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.supplier.model.Supplier;
import com.rollingstone.scm.supplier.model.SupplierContract;
import com.rollingstone.scm.supplier.model.SupplierItem;
import com.rollingstone.scm.supplier.model.SupplierItemSite;
import com.rollingstone.scm.supplier.model.SupplierSite;

/**
 * Resolves the business keys requests use into records: a supplier by code, one of its sites by site code, a sourced
 * item by the supplier's own SKU, an item site by SKU + site, a contract by number + revision. Everything below a
 * supplier is looked up within that supplier only, so codes may repeat across suppliers.
 */
@Component
public class SupplierRefs {

    private final Lookups lookups;
    private final Supplier.Repository suppliers;
    private final SupplierSite.Repository sites;
    private final SupplierItem.Repository items;
    private final SupplierItemSite.Repository itemSites;
    private final SupplierContract.Repository contracts;

    public SupplierRefs(Lookups lookups, Supplier.Repository suppliers, SupplierSite.Repository sites, SupplierItem.Repository items,
                        SupplierItemSite.Repository itemSites, SupplierContract.Repository contracts) {
        this.lookups = lookups;
        this.suppliers = suppliers;
        this.sites = sites;
        this.items = items;
        this.itemSites = itemSites;
        this.contracts = contracts;
    }

    public Supplier supplier(String tenantId, String code) {
        return lookups.require(suppliers, tenantId, code, MasterType.SUPPLIER, "supplierCode");
    }

    /** null when no site code is given (the record belongs to the supplier as a whole). */
    public SupplierSite siteOrNull(Supplier s, String siteCode) {
        return siteCode == null || siteCode.isBlank() ? null : site(s, siteCode);
    }

    public SupplierSite site(Supplier s, String siteCode) {
        String code = siteCode.trim().toUpperCase(Locale.ROOT);
        SupplierSite site = sites.findByTenantIdAndSupplierIdAndCode(s.getTenantId(), s.getId(), code)
                .orElseThrow(() -> unknown("siteCode", "supplier " + s.getCode() + " has no site '" + code + "'"));
        return usable(site, "siteCode", "site " + s.getCode() + "/" + code);
    }

    public SupplierItem item(Supplier s, String supplierSku) {
        String sku = supplierSku.trim();
        SupplierItem i = items.findByTenantIdAndSupplierIdAndSupplierSku(s.getTenantId(), s.getId(), sku)
                .orElseThrow(() -> unknown("supplierSku", "supplier " + s.getCode() + " sells no item under its SKU '" + sku + "'"));
        return usable(i, "supplierSku", "sourced item " + s.getCode() + "/" + sku);
    }

    public SupplierItemSite itemSite(Supplier s, String supplierSku, String siteCode) {
        SupplierItem i = item(s, supplierSku);
        SupplierSite site = site(s, siteCode);
        SupplierItemSite is = itemSites.findByTenantIdAndSupplierItemIdAndSiteId(s.getTenantId(), i.getId(), site.getId())
                .orElseThrow(() -> unknown("siteCode", s.getCode() + " does not supply " + i.getSupplierSku() + " from site " + site.getCode()
                        + "; add it under 'Item sites & lead times' first"));
        return usable(is, "siteCode", "item site " + i.getSupplierSku() + "@" + site.getCode());
    }

    public SupplierContract contract(Supplier s, String number, int revision) {
        String n = number.trim().toUpperCase(Locale.ROOT);
        SupplierContract c = contracts.findByTenantIdAndSupplierIdAndContractNumber(s.getTenantId(), s.getId(), n).stream()
                .filter(x -> x.getRevision() == revision).findFirst()
                .orElseThrow(() -> unknown("contractNumber", s.getCode() + " has no contract " + n + " revision " + revision));
        return usable(c, "contractNumber", "contract " + n + " rev " + revision);
    }

    public String supplierCode(Long supplierId) {
        return suppliers.findById(supplierId).map(Supplier::getCode).orElse("#" + supplierId);
    }

    public String siteCode(Long siteId) {
        return siteId == null ? null : sites.findById(siteId).map(SupplierSite::getCode).orElse("#" + siteId);
    }

    public SupplierItem itemById(Long id) {
        return items.findById(id).orElseThrow();
    }

    public SupplierItemSite itemSiteById(Long id) {
        return itemSites.findById(id).orElseThrow();
    }

    public SupplierSite siteById(Long id) {
        return sites.findById(id).orElseThrow();
    }

    public Supplier supplierById(Long id) {
        return suppliers.findById(id).orElseThrow();
    }

    public SupplierContract contractById(Long id) {
        return contracts.findById(id).orElseThrow();
    }

    private static <T extends GovernedEntity> T usable(T e, String field, String what) {
        if (e.getLifecycleStatus() == Lifecycle.ARCHIVED) {
            throw new ApiException.BusinessRule("REFERENCE_ARCHIVED", field + ": " + what + " is archived");
        }
        return e;
    }

    private static ApiException unknown(String field, String why) {
        return new ApiException.BusinessRule("UNKNOWN_REFERENCE", field + ": " + why);
    }
}
