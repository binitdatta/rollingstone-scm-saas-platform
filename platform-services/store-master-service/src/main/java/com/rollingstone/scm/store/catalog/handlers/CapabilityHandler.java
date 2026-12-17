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
 * What a store does for online orders (BOPIS, BORIS, ship-from-store, curbside, same-day), switched on or off, with a
 * daily limit and a cut-off. A capability is only switched on once the store can do it: pickup set up for BOPIS and
 * curbside (with parking spaces for curbside), fulfillment hours for ship-from-store and same-day, a returns area for BORIS.
 */
@Component
public class CapabilityHandler extends DetailHandler<StoreFulfillmentCapability, Requests.CapabilityRequest> {

    private final StoreFulfillmentCapability.Repository repository;
    private final StorePickupConfiguration.Repository pickups;
    private final StoreOperatingWindow.Repository windows;
    private final StoreStorageArea.Repository areas;
    private final StoreServiceRegion.Repository regions;
    private final StoreRefs refs;

    public CapabilityHandler(Lookups lookups, StoreFulfillmentCapability.Repository repository, StorePickupConfiguration.Repository pickups,
                             StoreOperatingWindow.Repository windows, StoreStorageArea.Repository areas, StoreServiceRegion.Repository regions,
                             StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.pickups = pickups;
        this.windows = windows;
        this.areas = areas;
        this.regions = regions;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.FULFILLMENT_CAPABILITY; }
    @Override public Class<Requests.CapabilityRequest> requestType() { return Requests.CapabilityRequest.class; }
    @Override public StoreFulfillmentCapability.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.options("capability", "Capability", List.of("BOPIS", "BORIS", "SHIP_FROM_STORE", "CURBSIDE", "SAME_DAY"),
                        "BOPIS = buy online, pick up in store; BORIS = buy online, return in store").fixed(),
                FieldSpec.bool("enabled", "Enabled", null),
                FieldSpec.number("dailyOrderLimit", "Daily order limit", false, "Empty = no limit"),
                FieldSpec.text("cutoffLocal", "Cut-off (local)", false, "HH:mm; orders after it go to the next day. Required for SAME_DAY"));
    }

    @Override
    public StoreFulfillmentCapability create(String tenantId, Requests.CapabilityRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        StoreFulfillmentCapability.Capability cap = Rules.oneOf(r.capability(), StoreFulfillmentCapability.Capability.class, "capability");
        repository.findByTenantIdAndStoreId(tenantId, store.getId()).stream().filter(o -> o.getCapability() == cap).findFirst().ifPresent(o -> {
            throw new ApiException.Conflict("CAPABILITY_EXISTS", "Store " + store.getStoreCode() + " already has " + cap + " (#" + o.getId()
                    + ", " + o.getLifecycleStatus() + "); switch it on or off there");
        });
        StoreFulfillmentCapability c = new StoreFulfillmentCapability(tenantId);
        c.setStoreId(store.getId());
        c.setCapability(cap);
        fill(c, r);
        return c;
    }

    @Override
    public void apply(StoreFulfillmentCapability c, Requests.CapabilityRequest r) {
        if (Rules.oneOf(r.capability(), StoreFulfillmentCapability.Capability.class, "capability") != c.getCapability()) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [capability]");
        }
        if (!r.enabled() && Boolean.TRUE.equals(c.isEnabled())) {
            long serving = servingRegions(c);
            if (serving > 0) {
                throw new ApiException.BusinessRule("REGIONS_DEPEND_ON_CAPABILITY", serving + " active service region(s) send " + c.getCapability()
                        + " orders to this store; deactivate them before switching it off");
            }
        }
        fill(c, r);
    }

    private void fill(StoreFulfillmentCapability c, Requests.CapabilityRequest r) {
        if (r.enabled()) {
            String tenant = c.getTenantId();
            Long store = c.getStoreId();
            switch (c.getCapability()) {
                case BOPIS, CURBSIDE -> {
                    StorePickupConfiguration pickup = pickups.findByTenantIdAndStoreId(tenant, store).filter(Rules::live)
                            .orElseThrow(() -> new ApiException.BusinessRule("PICKUP_NOT_CONFIGURED", c.getCapability()
                                    + " needs a pickup setup (staging area, hold time) first"));
                    if (c.getCapability() == StoreFulfillmentCapability.Capability.CURBSIDE && pickup.getCurbsideSpaces() < 1) {
                        throw new ApiException.BusinessRule("NO_CURBSIDE_SPACES", "CURBSIDE needs at least one curbside parking space in the pickup setup");
                    }
                }
                case SHIP_FROM_STORE, SAME_DAY -> {
                    boolean hours = windows.findByTenantIdAndStoreId(tenant, store).stream()
                            .anyMatch(w -> Rules.live(w) && w.getWindowType() == StoreOperatingWindow.WindowType.FULFILLMENT);
                    if (!hours) {
                        throw new ApiException.BusinessRule("NO_FULFILLMENT_HOURS", c.getCapability() + " needs FULFILLMENT hours: when staff pick orders");
                    }
                }
                case BORIS -> {
                    boolean returns = areas.findByTenantIdAndStoreId(tenant, store).stream()
                            .anyMatch(a -> Rules.live(a) && a.getAreaType() == StoreStorageArea.AreaType.RETURNS);
                    if (!returns) {
                        throw new ApiException.BusinessRule("NO_RETURNS_AREA", "BORIS needs a RETURNS storage area for what comes back");
                    }
                }
            }
            if (c.getCapability() == StoreFulfillmentCapability.Capability.SAME_DAY && r.cutoffLocal() == null) {
                throw new ApiException.BusinessRule("CUTOFF_REQUIRED", "SAME_DAY needs a cut-off: until when an order still goes out today");
            }
        }
        c.setEnabled(r.enabled());
        c.setDailyOrderLimit(r.dailyOrderLimit());
        c.setCutoffLocal(r.cutoffLocal());
    }

    private long servingRegions(StoreFulfillmentCapability c) {
        return regions.findByTenantIdAndStoreId(c.getTenantId(), c.getStoreId()).stream()
                .filter(g -> g.isActive() && g.getServiceType().equals(c.getCapability().name())).count();
    }

    @Override
    protected void describe(StoreFulfillmentCapability c, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(c.getStoreId()));
        v.put("capability", c.getCapability().name());
        v.put("enabled", c.isEnabled());
        v.put("dailyOrderLimit", c.getDailyOrderLimit());
        v.put("cutoffLocal", c.getCutoffLocal());
    }

    @Override
    public List<GovernedEntity> parents(StoreFulfillmentCapability c) {
        return List.of(refs.storeById(c.getStoreId()));
    }

    @Override
    public long activeDependents(StoreFulfillmentCapability c) {
        return servingRegions(c);
    }

    @Override
    public String summary(StoreFulfillmentCapability c) {
        return refs.storeCode(c.getStoreId()) + " " + c.getCapability() + (Boolean.TRUE.equals(c.isEnabled()) ? " on" : " off");
    }
}
