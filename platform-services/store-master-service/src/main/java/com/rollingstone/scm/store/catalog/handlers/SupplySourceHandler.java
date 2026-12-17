package com.rollingstone.scm.store.catalog.handlers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.store.catalog.CodedHandler;
import com.rollingstone.scm.store.catalog.DetailHandler;
import com.rollingstone.scm.store.catalog.FieldSpec;
import com.rollingstone.scm.store.catalog.Lookups;
import com.rollingstone.scm.store.catalog.MasterType;
import com.rollingstone.scm.store.catalog.Requests;
import com.rollingstone.scm.store.catalog.TypeHandler;
import com.rollingstone.scm.store.common.error.ApiException;
import com.rollingstone.scm.store.model.*;
import com.rollingstone.scm.store.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.store.remote.OwnerServices;
import com.rollingstone.scm.store.remote.OwnerServices.Ref;

/**
 * Where a store is replenished from (a DC, or another store for transfers), in priority order, with the lead time from
 * order to arrival. A source is never the store itself; two sources of one store never share a priority at the same time.
 */
@Component
public class SupplySourceHandler extends DetailHandler<StoreSupplySource, Requests.SupplySourceRequest> {

    private final StoreSupplySource.Repository repository;
    private final StoreDeliverySchedule.Repository deliveries;
    private final OwnerServices owners;
    private final StoreRefs refs;

    public SupplySourceHandler(Lookups lookups, StoreSupplySource.Repository repository, StoreDeliverySchedule.Repository deliveries,
                               OwnerServices owners, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.deliveries = deliveries;
        this.owners = owners;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.SUPPLY_SOURCE; }
    @Override public Class<Requests.SupplySourceRequest> requestType() { return Requests.SupplySourceRequest.class; }
    @Override public StoreSupplySource.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.text("sourceFacilityCode", "Source facility", true, "A facility in enterprise-service, e.g. DC-CHI").fixed(),
                FieldSpec.number("priority", "Priority", true, "1 = first choice"),
                FieldSpec.number("leadTimeDays", "Lead time (days)", true, "From order to arrival at the store"),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open"));
    }

    @Override
    public StoreSupplySource create(String tenantId, Requests.SupplySourceRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        String source = r.sourceFacilityCode().trim();
        if (source.equals(store.getFacilityRef())) {
            throw new ApiException.BusinessRule("SOURCE_IS_STORE_ITSELF", "Store " + store.getStoreCode() + " stands on " + source
                    + "; it cannot supply itself");
        }
        owners.requireActive(tenantId, List.of(Ref.facility(source, "sourceFacilityCode")));
        StoreSupplySource s = new StoreSupplySource(tenantId);
        s.setStoreId(store.getId());
        s.setSourceFacilityRef(source);
        fill(s, r);
        return s;
    }

    @Override
    public void apply(StoreSupplySource s, Requests.SupplySourceRequest r) {
        if (!r.sourceFacilityCode().trim().equals(s.getSourceFacilityRef())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [sourceFacilityCode]");
        }
        fill(s, r);
    }

    private void fill(StoreSupplySource s, Requests.SupplySourceRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        for (StoreSupplySource o : repository.findByTenantIdAndStoreId(s.getTenantId(), s.getStoreId())) {
            if (Objects.equals(o.getId(), s.getId()) || !Rules.live(o) || !Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo())) {
                continue;
            }
            if (o.getSourceFacilityRef().equals(s.getSourceFacilityRef())) {
                throw new ApiException.Conflict("SUPPLY_SOURCE_OVERLAP", o.getSourceFacilityRef() + " already supplies this store from "
                        + o.getValidFrom() + " (#" + o.getId() + "); end it first");
            }
            if (o.getPriority().equals(r.priority())) {
                throw new ApiException.Conflict("PRIORITY_TAKEN", "Priority " + r.priority() + " is " + o.getSourceFacilityRef() + " then (#"
                        + o.getId() + "); give each source its own priority");
            }
        }
        s.setPriority(r.priority());
        s.setLeadTimeDays(r.leadTimeDays());
        s.setValidFrom(r.validFrom());
        s.setValidTo(r.validTo());
    }

    @Override
    protected void describe(StoreSupplySource s, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(s.getStoreId()));
        v.put("sourceFacilityCode", s.getSourceFacilityRef());
        v.put("priority", s.getPriority());
        v.put("leadTimeDays", s.getLeadTimeDays());
        v.put("validFrom", s.getValidFrom());
        v.put("validTo", s.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(StoreSupplySource s) {
        return List.of(refs.storeById(s.getStoreId()));
    }

    /** Deliveries come from a source: stop them before the source. */
    @Override
    public long activeDependents(StoreSupplySource s) {
        return deliveries.findByTenantIdAndStoreId(s.getTenantId(), s.getStoreId()).stream()
                .filter(d -> d.isActive() && d.getSourceFacilityRef().equals(s.getSourceFacilityRef())).count();
    }

    @Override
    public String summary(StoreSupplySource s) {
        return refs.storeCode(s.getStoreId()) + " from " + s.getSourceFacilityRef() + " (" + s.getPriority() + ")";
    }
}
