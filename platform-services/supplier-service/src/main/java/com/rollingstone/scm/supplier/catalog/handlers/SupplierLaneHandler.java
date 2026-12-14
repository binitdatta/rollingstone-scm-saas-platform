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
 * How goods travel from a supplier site to one of the tenant's facilities: transit days and the incoterm (who pays
 * and carries the risk on the way). The facility is checked with enterprise-service, the incoterm with
 * reference-data-service. Total lead time to a facility = production + handling + transit.
 */
@Component
public class SupplierLaneHandler extends DetailHandler<SupplierLane, Requests.SupplierLaneRequest> {

    private final SupplierLane.Repository repository;
    private final SupplierRefs refs;
    private final OwnerServices owners;

    public SupplierLaneHandler(Lookups lookups, SupplierLane.Repository repository, SupplierRefs refs, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_LANE; }
    @Override public Class<Requests.SupplierLaneRequest> requestType() { return Requests.SupplierLaneRequest.class; }
    @Override public SupplierLane.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.text("supplierSku", "Supplier's SKU", true, null).fixed(),
                FieldSpec.text("siteCode", "From site", true, null).fixed(),
                FieldSpec.text("destinationFacilityCode", "To facility", true, "From enterprise data, e.g. DC-CHI").fixed(),
                FieldSpec.number("transitDays", "Transit (days)", true, null),
                FieldSpec.text("incotermCode", "Incoterm", true, "From reference data, e.g. FOB, DAP"));
    }

    @Override
    public SupplierLane create(String tenantId, Requests.SupplierLaneRequest r) {
        SupplierLane l = new SupplierLane(tenantId);
        fill(l, r);
        return l;
    }

    @Override
    public void apply(SupplierLane l, Requests.SupplierLaneRequest r) {
        fill(l, r);
    }

    private void fill(SupplierLane l, Requests.SupplierLaneRequest r) {
        Supplier s = refs.supplier(l.getTenantId(), r.supplierCode());
        SupplierItemSite is = refs.itemSite(s, r.supplierSku(), r.siteCode());
        repository.findByTenantIdAndSupplierItemSiteIdAndDestinationFacilityRef(l.getTenantId(), is.getId(), r.destinationFacilityCode())
                .filter(o -> !o.getId().equals(l.getId()))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("LANE_EXISTS", "There is already a lane from " + r.siteCode() + " to " + r.destinationFacilityCode()
                            + " for " + r.supplierSku() + " (#" + o.getId() + ")");
                });
        List<Ref> check = new ArrayList<>();
        if (!r.destinationFacilityCode().equals(l.getDestinationFacilityRef())) {
            check.add(Ref.facility(r.destinationFacilityCode(), "destinationFacilityCode"));
        }
        if (!r.incotermCode().equals(l.getIncotermCode())) {
            check.add(Ref.incoterm(r.incotermCode(), "incotermCode"));
        }
        owners.requireActive(l.getTenantId(), check);
        l.update(is.getId(), r.destinationFacilityCode(), r.transitDays(), r.incotermCode());
    }

    @Override
    protected void describe(SupplierLane l, Map<String, Object> v) {
        SupplierItemSite is = refs.itemSiteById(l.getSupplierItemSiteId());
        SupplierItem item = refs.itemById(is.getSupplierItemId());
        v.put("supplierCode", refs.supplierCode(is.getSupplierId()));
        v.put("supplierSku", item.getSupplierSku());
        v.put("itemCode", item.getItemRef());
        v.put("siteCode", refs.siteCode(is.getSiteId()));
        v.put("destinationFacilityCode", l.getDestinationFacilityRef());
        v.put("transitDays", l.getTransitDays());
        v.put("incotermCode", l.getIncotermCode());
        v.put("totalLeadDays", is.getProductionLeadDays() + is.getHandlingLeadDays() + l.getTransitDays());
    }

    @Override
    public List<GovernedEntity> parents(SupplierLane l) {
        return List.of(refs.itemSiteById(l.getSupplierItemSiteId()));
    }

    @Override
    public String summary(SupplierLane l) {
        SupplierItemSite is = refs.itemSiteById(l.getSupplierItemSiteId());
        return refs.siteCode(is.getSiteId()) + " -> " + l.getDestinationFacilityRef() + " " + l.getTransitDays() + " d " + l.getIncotermCode();
    }
}
