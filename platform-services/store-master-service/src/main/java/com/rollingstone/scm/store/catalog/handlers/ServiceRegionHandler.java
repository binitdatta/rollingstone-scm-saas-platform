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
 * Which customers a store serves: postal codes starting with a prefix, for a service (same-day, ship-from-store, BOPIS,
 * curbside). The longest matching prefix wins, then the lowest priority; two stores never share a priority on the same
 * prefix and service. A region is approved only while the store has that capability switched on.
 */
@Component
public class ServiceRegionHandler extends DetailHandler<StoreServiceRegion, Requests.ServiceRegionRequest> {

    private final StoreServiceRegion.Repository repository;
    private final StoreFulfillmentCapability.Repository capabilities;
    private final OwnerServices owners;
    private final StoreRefs refs;

    public ServiceRegionHandler(Lookups lookups, StoreServiceRegion.Repository repository, StoreFulfillmentCapability.Repository capabilities,
                                OwnerServices owners, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.capabilities = capabilities;
        this.owners = owners;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.SERVICE_REGION; }
    @Override public Class<Requests.ServiceRegionRequest> requestType() { return Requests.ServiceRegionRequest.class; }
    @Override public StoreServiceRegion.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.text("countryCode", "Country", true, "ISO alpha-2, e.g. US").fixed(),
                FieldSpec.text("postalPrefix", "Postal prefix", true, "e.g. 606 for Chicago, M4 for Manchester").fixed(),
                FieldSpec.options("serviceType", "Service", Rules.REGION_SERVICES, "The store must have this capability switched on").fixed(),
                FieldSpec.number("priority", "Priority", true, "1 = first choice among stores for this prefix"));
    }

    @Override
    public StoreServiceRegion create(String tenantId, Requests.ServiceRegionRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        String country = r.countryCode().trim();
        String prefix = Rules.postal(r.postalPrefix());
        String service = Rules.oneOf(r.serviceType(), Rules.REGION_SERVICES, "serviceType");
        repository.findByTenantIdAndStoreId(tenantId, store.getId()).stream()
                .filter(o -> o.getCountryCode().equals(country) && o.getPostalPrefix().equals(prefix) && o.getServiceType().equals(service))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("REGION_EXISTS", "Store " + store.getStoreCode() + " already serves " + country + " " + prefix
                            + " for " + service + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
                });
        owners.requireActive(tenantId, List.of(Ref.country(country, "countryCode")));
        StoreServiceRegion g = new StoreServiceRegion(tenantId);
        g.setStoreId(store.getId());
        g.setCountryCode(country);
        g.setPostalPrefix(prefix);
        g.setServiceType(service);
        fill(g, r);
        return g;
    }

    @Override
    public void apply(StoreServiceRegion g, Requests.ServiceRegionRequest r) {
        if (!r.countryCode().trim().equals(g.getCountryCode()) || !Rules.postal(r.postalPrefix()).equals(g.getPostalPrefix())
                || !Rules.oneOf(r.serviceType(), Rules.REGION_SERVICES, "serviceType").equals(g.getServiceType())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [countryCode, postalPrefix, serviceType]");
        }
        fill(g, r);
    }

    private void fill(StoreServiceRegion g, Requests.ServiceRegionRequest r) {
        repository.findByTenantIdAndCountryCode(g.getTenantId(), g.getCountryCode()).stream()
                .filter(o -> !Objects.equals(o.getId(), g.getId()) && Rules.live(o) && !o.getStoreId().equals(g.getStoreId())
                        && o.getPostalPrefix().equals(g.getPostalPrefix()) && o.getServiceType().equals(g.getServiceType())
                        && o.getPriority().equals(r.priority()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("REGION_PRIORITY_TAKEN", "Store " + refs.storeCode(o.getStoreId()) + " already has priority "
                            + r.priority() + " for " + g.getServiceType() + " in " + g.getCountryCode() + " " + g.getPostalPrefix()
                            + " (#" + o.getId() + "); orders need one first choice");
                });
        g.setPriority(r.priority());
    }

    @Override
    public void readyToActivate(StoreServiceRegion g) {
        boolean on = capabilities.findByTenantIdAndStoreId(g.getTenantId(), g.getStoreId()).stream()
                .anyMatch(c -> Rules.pendingOrActive(c) && Boolean.TRUE.equals(c.isEnabled()) && c.getCapability().name().equals(g.getServiceType()));
        if (!on) {
            throw new ApiException.BusinessRule("CAPABILITY_NOT_ENABLED", "Store " + refs.storeCode(g.getStoreId()) + " does not have "
                    + g.getServiceType() + " switched on; orders sent here could not be served");
        }
    }

    @Override
    protected void describe(StoreServiceRegion g, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(g.getStoreId()));
        v.put("countryCode", g.getCountryCode());
        v.put("postalPrefix", g.getPostalPrefix());
        v.put("serviceType", g.getServiceType());
        v.put("priority", g.getPriority());
    }

    @Override
    public List<GovernedEntity> parents(StoreServiceRegion g) {
        return List.of(refs.storeById(g.getStoreId()));
    }

    @Override
    public String summary(StoreServiceRegion g) {
        return refs.storeCode(g.getStoreId()) + " " + g.getServiceType() + " " + g.getCountryCode() + " " + g.getPostalPrefix() + "*";
    }
}
