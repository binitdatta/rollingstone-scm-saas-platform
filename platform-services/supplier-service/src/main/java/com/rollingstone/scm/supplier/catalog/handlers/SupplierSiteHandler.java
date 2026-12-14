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
 * A site of a supplier: a factory, a warehouse it ships from, or an office. The site code is unique within the
 * supplier (two suppliers may both have a site PLANT-1). The time zone must be an IANA region, because lead times
 * and appointment windows are planned in the site's local time.
 */
@Component
public class SupplierSiteHandler extends DetailHandler<SupplierSite, Requests.SupplierSiteRequest> {

    private final SupplierSite.Repository repository;
    private final SupplierRefs refs;
    private final SupplierItemSite.Repository itemSites;

    public SupplierSiteHandler(Lookups lookups, SupplierSite.Repository repository, SupplierRefs refs, SupplierItemSite.Repository itemSites) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.itemSites = itemSites;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_SITE; }
    @Override public Class<Requests.SupplierSiteRequest> requestType() { return Requests.SupplierSiteRequest.class; }
    @Override public SupplierSite.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.text("code", "Site code", true, "Unique within the supplier, e.g. PLANT-1").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.options("siteType", "Site type", List.of("MANUFACTURING", "WAREHOUSE", "OFFICE", "OTHER"), null).locked(),
                FieldSpec.of("timeZone", "Time zone", "TIMEZONE", true, "IANA region, e.g. Europe/Berlin"));
    }

    @Override
    public SupplierSite create(String tenantId, Requests.SupplierSiteRequest r) {
        SupplierSite site = new SupplierSite(tenantId);
        fill(site, r);
        return site;
    }

    @Override
    public void apply(SupplierSite site, Requests.SupplierSiteRequest r) {
        fill(site, r);
    }

    private void fill(SupplierSite site, Requests.SupplierSiteRequest r) {
        Supplier s = refs.supplier(site.getTenantId(), r.supplierCode());
        repository.findByTenantIdAndSupplierIdAndCode(site.getTenantId(), s.getId(), r.code())
                .filter(o -> !o.getId().equals(site.getId()))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("SITE_CODE_EXISTS", "Supplier " + s.getCode() + " already has a site " + r.code());
                });
        site.update(s.getId(), r.code(), r.name().trim(), SupplierSite.SiteType.valueOf(r.siteType()), timeZone(r.timeZone()));
    }

    static String timeZone(String zone) {
        String z = zone.trim();
        try {
            java.time.ZoneId id = java.time.ZoneId.of(z);
            if (id instanceof ZoneOffset || !z.contains("/")) {
                throw new java.time.DateTimeException("not a region");
            }
            return id.getId();
        } catch (java.time.DateTimeException e) {
            throw new ApiException.BusinessRule("INVALID_TIME_ZONE", "timeZone must be an IANA region such as Europe/Berlin or Asia/Shanghai"
                    + " (got '" + zone + "'); fixed offsets ignore daylight saving time");
        }
    }

    @Override
    protected void describe(SupplierSite site, Map<String, Object> v) {
        v.put("supplierCode", refs.supplierCode(site.getSupplierId()));
        v.put("code", site.getCode());
        v.put("name", site.getName());
        v.put("siteType", site.getSiteType().name());
        v.put("timeZone", site.getTimeZone());
    }

    @Override
    public List<GovernedEntity> parents(SupplierSite site) {
        return List.of(refs.supplierById(site.getSupplierId()));
    }

    @Override
    public long activeDependents(SupplierSite site) {
        return itemSites.countByTenantIdAndSiteIdAndLifecycleStatus(site.getTenantId(), site.getId(), Lifecycle.ACTIVE);
    }

    @Override
    public String summary(SupplierSite site) {
        return refs.supplierCode(site.getSupplierId()) + "/" + site.getCode() + " - " + site.getName();
    }
}
