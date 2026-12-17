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
 * How pickup works at a store: where orders wait (a PICKUP area), how long they are held, how a customer proves the
 * order is theirs, and how many curbside spaces there are. One per store.
 */
@Component
public class PickupConfigHandler extends DetailHandler<StorePickupConfiguration, Requests.PickupConfigRequest> {

    private final StorePickupConfiguration.Repository repository;
    private final StoreFulfillmentCapability.Repository capabilities;
    private final StoreRefs refs;

    public PickupConfigHandler(Lookups lookups, StorePickupConfiguration.Repository repository, StoreFulfillmentCapability.Repository capabilities,
                               StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.capabilities = capabilities;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.PICKUP_CONFIG; }
    @Override public Class<Requests.PickupConfigRequest> requestType() { return Requests.PickupConfigRequest.class; }
    @Override public StorePickupConfiguration.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.text("stagingAreaCode", "Staging area", true, "A PICKUP area of the store"),
                FieldSpec.number("holdHours", "Hold (hours)", true, "How long an order waits before it is put back"),
                FieldSpec.options("verificationMethod", "Verification", Rules.VERIFICATION_METHODS, "How the customer proves the order is theirs"),
                FieldSpec.number("curbsideSpaces", "Curbside spaces", true, "0 = no curbside"));
    }

    @Override
    public StorePickupConfiguration create(String tenantId, Requests.PickupConfigRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        repository.findByTenantIdAndStoreId(tenantId, store.getId()).ifPresent(o -> {
            throw new ApiException.Conflict("PICKUP_CONFIG_EXISTS", "Store " + store.getStoreCode() + " already has a pickup setup (#" + o.getId()
                    + ", " + o.getLifecycleStatus() + "); edit it");
        });
        StorePickupConfiguration p = new StorePickupConfiguration(tenantId);
        p.setStoreId(store.getId());
        fill(p, store, r);
        return p;
    }

    @Override
    public void apply(StorePickupConfiguration p, Requests.PickupConfigRequest r) {
        if (r.curbsideSpaces() < 1 && curbsideOn(p)) {
            throw new ApiException.BusinessRule("CURBSIDE_IN_USE", "CURBSIDE is switched on at this store; switch it off before removing"
                    + " the last curbside space");
        }
        fill(p, refs.storeById(p.getStoreId()), r);
    }

    private boolean curbsideOn(StorePickupConfiguration p) {
        return capabilities.findByTenantIdAndStoreId(p.getTenantId(), p.getStoreId()).stream()
                .anyMatch(c -> Rules.live(c) && Boolean.TRUE.equals(c.isEnabled()) && c.getCapability() == StoreFulfillmentCapability.Capability.CURBSIDE);
    }

    private void fill(StorePickupConfiguration p, RetailStore store, Requests.PickupConfigRequest r) {
        StoreStorageArea area = refs.area(store, r.stagingAreaCode(), "stagingAreaCode");
        if (area.getAreaType() != StoreStorageArea.AreaType.PICKUP) {
            throw new ApiException.BusinessRule("STAGING_AREA_NOT_PICKUP", "Area " + area.getCode() + " is " + area.getAreaType()
                    + "; orders wait in a PICKUP area");
        }
        p.setStagingAreaId(area.getId());
        p.setHoldHours(r.holdHours());
        p.setVerificationMethod(Rules.oneOf(r.verificationMethod(), Rules.VERIFICATION_METHODS, "verificationMethod"));
        p.setCurbsideSpaces(r.curbsideSpaces());
    }

    @Override
    protected void describe(StorePickupConfiguration p, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(p.getStoreId()));
        v.put("stagingAreaCode", refs.areaCode(p.getStagingAreaId()));
        v.put("holdHours", p.getHoldHours());
        v.put("verificationMethod", p.getVerificationMethod());
        v.put("curbsideSpaces", p.getCurbsideSpaces());
    }

    @Override
    public List<GovernedEntity> parents(StorePickupConfiguration p) {
        return List.of(refs.storeById(p.getStoreId()), refs.areaById(p.getStagingAreaId()));
    }

    /** Switched-on BOPIS and curbside rely on the pickup setup. */
    @Override
    public long activeDependents(StorePickupConfiguration p) {
        return capabilities.findByTenantIdAndStoreId(p.getTenantId(), p.getStoreId()).stream()
                .filter(c -> c.isActive() && Boolean.TRUE.equals(c.isEnabled())
                        && (c.getCapability() == StoreFulfillmentCapability.Capability.BOPIS || c.getCapability() == StoreFulfillmentCapability.Capability.CURBSIDE))
                .count();
    }

    @Override
    public String summary(StorePickupConfiguration p) {
        return refs.storeCode(p.getStoreId()) + " pickup setup";
    }
}
