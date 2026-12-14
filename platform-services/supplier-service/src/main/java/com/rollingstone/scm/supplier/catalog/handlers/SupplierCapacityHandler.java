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
 * How much of an item a supplier site can deliver in a period (half-open: start inclusive, end exclusive), and how
 * much of it is already committed to orders. Periods of one item site may not overlap; committed never exceeds
 * available. Quantities are in the item's purchase unit. Both quantities stay editable while ACTIVE: capacity moves.
 */
@Component
public class SupplierCapacityHandler extends DetailHandler<SupplierCapacity, Requests.SupplierCapacityRequest> {

    private final SupplierCapacity.Repository repository;
    private final SupplierRefs refs;

    public SupplierCapacityHandler(Lookups lookups, SupplierCapacity.Repository repository, SupplierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_CAPACITY; }
    @Override public Class<Requests.SupplierCapacityRequest> requestType() { return Requests.SupplierCapacityRequest.class; }
    @Override public SupplierCapacity.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.text("supplierSku", "Supplier's SKU", true, null).fixed(),
                FieldSpec.text("siteCode", "Site", true, null).fixed(),
                FieldSpec.of("periodStart", "Period start", "DATE", true, null).fixed(),
                FieldSpec.of("periodEnd", "Period end (exclusive)", "DATE", true, null).locked(),
                FieldSpec.decimal("availableQuantity", "Available (purchase units)", true, null),
                FieldSpec.decimal("committedQuantity", "Committed (purchase units)", false, "Default 0"));
    }

    @Override
    public SupplierCapacity create(String tenantId, Requests.SupplierCapacityRequest r) {
        SupplierCapacity c = new SupplierCapacity(tenantId);
        fill(c, r);
        return c;
    }

    @Override
    public void apply(SupplierCapacity c, Requests.SupplierCapacityRequest r) {
        fill(c, r);
    }

    private void fill(SupplierCapacity c, Requests.SupplierCapacityRequest r) {
        Supplier s = refs.supplier(c.getTenantId(), r.supplierCode());
        SupplierItemSite is = refs.itemSite(s, r.supplierSku(), r.siteCode());
        Rules.period(r.periodStart(), r.periodEnd(), "periodStart", "periodEnd");
        BigDecimal committed = r.committedQuantity() == null ? BigDecimal.ZERO : r.committedQuantity();
        if (committed.compareTo(r.availableQuantity()) > 0) {
            throw new ApiException.BusinessRule("OVERCOMMITTED", "Committed (" + Rules.plain(committed) + ") exceeds available ("
                    + Rules.plain(r.availableQuantity()) + ")");
        }
        for (SupplierCapacity o : repository.findByTenantIdAndSupplierItemSiteId(c.getTenantId(), is.getId())) {
            if ((c.getId() == null || !o.getId().equals(c.getId())) && Rules.live(o)
                    && Rules.overlaps(o.getPeriodStart(), o.getPeriodEnd(), r.periodStart(), r.periodEnd())) {
                throw new ApiException.Conflict("PERIOD_OVERLAP", "Capacity for " + o.getPeriodStart() + " until " + o.getPeriodEnd()
                        + " already covers part of this period (#" + o.getId() + ")");
            }
        }
        c.update(is.getId(), r.periodStart(), r.periodEnd(), r.availableQuantity(), committed);
    }

    @Override
    protected void describe(SupplierCapacity c, Map<String, Object> v) {
        SupplierItemSite is = refs.itemSiteById(c.getSupplierItemSiteId());
        SupplierItem item = refs.itemById(is.getSupplierItemId());
        v.put("supplierCode", refs.supplierCode(is.getSupplierId()));
        v.put("supplierSku", item.getSupplierSku());
        v.put("itemCode", item.getItemRef());
        v.put("siteCode", refs.siteCode(is.getSiteId()));
        v.put("periodStart", c.getPeriodStart());
        v.put("periodEnd", c.getPeriodEnd());
        v.put("availableQuantity", Rules.num(c.getAvailableQuantity()));
        v.put("committedQuantity", Rules.num(c.getCommittedQuantity()));
        v.put("freeQuantity", Rules.num(c.getAvailableQuantity().subtract(c.getCommittedQuantity())));
    }

    @Override
    public List<GovernedEntity> parents(SupplierCapacity c) {
        return List.of(refs.itemSiteById(c.getSupplierItemSiteId()));
    }

    @Override
    public String summary(SupplierCapacity c) {
        return "capacity " + c.getPeriodStart() + ".." + c.getPeriodEnd() + " " + Rules.plain(c.getAvailableQuantity());
    }
}
