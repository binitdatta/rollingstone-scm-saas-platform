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
 * Where a supplier makes or ships a sourced item from: the site (a factory or warehouse, not an office), the country
 * of origin (customs) and the lead time - production days plus handling days until the goods leave the site. Lanes
 * and capacity hang on it.
 */
@Component
public class SupplierItemSiteHandler extends DetailHandler<SupplierItemSite, Requests.SupplierItemSiteRequest> {

    private final SupplierItemSite.Repository repository;
    private final SupplierRefs refs;
    private final SupplierLane.Repository lanes;
    private final SupplierCapacity.Repository capacities;
    private final OwnerServices owners;

    public SupplierItemSiteHandler(Lookups lookups, SupplierItemSite.Repository repository, SupplierRefs refs, SupplierLane.Repository lanes,
                                   SupplierCapacity.Repository capacities, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.lanes = lanes;
        this.capacities = capacities;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_ITEM_SITE; }
    @Override public Class<Requests.SupplierItemSiteRequest> requestType() { return Requests.SupplierItemSiteRequest.class; }
    @Override public SupplierItemSite.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.text("supplierSku", "Supplier's SKU", true, null).fixed(),
                FieldSpec.text("siteCode", "Site", true, "A MANUFACTURING or WAREHOUSE site of the supplier").fixed(),
                FieldSpec.text("originCountry", "Country of origin", true, "ISO alpha-2"),
                FieldSpec.number("productionLeadDays", "Production lead time (days)", true, null),
                FieldSpec.number("handlingLeadDays", "Handling time (days)", false, "Packing and loading; default 0"));
    }

    @Override
    public SupplierItemSite create(String tenantId, Requests.SupplierItemSiteRequest r) {
        SupplierItemSite is = new SupplierItemSite(tenantId);
        fill(is, r);
        return is;
    }

    @Override
    public void apply(SupplierItemSite is, Requests.SupplierItemSiteRequest r) {
        fill(is, r);
    }

    private void fill(SupplierItemSite is, Requests.SupplierItemSiteRequest r) {
        Supplier s = refs.supplier(is.getTenantId(), r.supplierCode());
        SupplierItem item = refs.item(s, r.supplierSku());
        SupplierSite site = refs.site(s, r.siteCode());
        if (site.getSiteType() == SupplierSite.SiteType.OFFICE) {
            throw new ApiException.BusinessRule("SITE_CANNOT_SHIP", "Site " + site.getCode() + " is an OFFICE; goods come from a MANUFACTURING or WAREHOUSE site");
        }
        repository.findByTenantIdAndSupplierItemIdAndSiteId(is.getTenantId(), item.getId(), site.getId()).filter(o -> !o.getId().equals(is.getId()))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("ITEM_SITE_EXISTS", item.getSupplierSku() + " is already supplied from " + site.getCode() + " (#" + o.getId() + ")");
                });
        if (!r.originCountry().equals(is.getOriginCountry())) {
            owners.requireActive(is.getTenantId(), List.of(Ref.country(r.originCountry(), "originCountry")));
        }
        is.update(s.getId(), item.getId(), site.getId(), r.originCountry(), r.productionLeadDays(), r.handlingLeadDays() == null ? 0 : r.handlingLeadDays());
    }

    @Override
    public long activeDependents(SupplierItemSite is) {
        return lanes.countByTenantIdAndSupplierItemSiteIdAndLifecycleStatus(is.getTenantId(), is.getId(), Lifecycle.ACTIVE)
                + capacities.countByTenantIdAndSupplierItemSiteIdAndLifecycleStatus(is.getTenantId(), is.getId(), Lifecycle.ACTIVE);
    }

    @Override
    protected void describe(SupplierItemSite is, Map<String, Object> v) {
        SupplierItem item = refs.itemById(is.getSupplierItemId());
        v.put("supplierCode", refs.supplierCode(is.getSupplierId()));
        v.put("supplierSku", item.getSupplierSku());
        v.put("itemCode", item.getItemRef());
        v.put("siteCode", refs.siteCode(is.getSiteId()));
        v.put("originCountry", is.getOriginCountry());
        v.put("productionLeadDays", is.getProductionLeadDays());
        v.put("handlingLeadDays", is.getHandlingLeadDays());
    }

    @Override
    public List<GovernedEntity> parents(SupplierItemSite is) {
        return List.of(refs.itemById(is.getSupplierItemId()), refs.siteById(is.getSiteId()));
    }

    @Override
    public String summary(SupplierItemSite is) {
        return refs.supplierCode(is.getSupplierId()) + " " + refs.itemById(is.getSupplierItemId()).getSupplierSku() + "@" + refs.siteCode(is.getSiteId());
    }
}
