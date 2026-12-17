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
 * What a store can take in one delivery. Without a dock it is unloaded from the kerb: the truck needs a liftgate and may
 * be at most 28 ft (a box truck or pup trailer, not a 53' trailer). One per store.
 */
@Component
public class ReceivingProfileHandler extends DetailHandler<StoreReceivingProfile, Requests.ReceivingProfileRequest> {

    private final StoreReceivingProfile.Repository repository;
    private final StoreRefs refs;

    public ReceivingProfileHandler(Lookups lookups, StoreReceivingProfile.Repository repository, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.RECEIVING_PROFILE; }
    @Override public Class<Requests.ReceivingProfileRequest> requestType() { return Requests.ReceivingProfileRequest.class; }
    @Override public StoreReceivingProfile.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.number("maxPalletsPerDelivery", "Max pallets per delivery", true, null),
                FieldSpec.number("maxCasesPerDelivery", "Max cases per delivery", true, null),
                FieldSpec.decimal("maxTrailerLengthFt", "Max trailer length (ft)", false, "Required without a dock (at most 28)"),
                FieldSpec.bool("dockAvailable", "Dock", "A loading dock at trailer height"),
                FieldSpec.bool("liftgateRequired", "Liftgate required", "Always without a dock"),
                FieldSpec.bool("appointmentRequired", "Appointment required", null));
    }

    @Override
    public StoreReceivingProfile create(String tenantId, Requests.ReceivingProfileRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        repository.findByTenantIdAndStoreId(tenantId, store.getId()).ifPresent(o -> {
            throw new ApiException.Conflict("RECEIVING_PROFILE_EXISTS", "Store " + store.getStoreCode() + " already has receiving limits (#"
                    + o.getId() + ", " + o.getLifecycleStatus() + "); edit them");
        });
        StoreReceivingProfile p = new StoreReceivingProfile(tenantId);
        p.setStoreId(store.getId());
        fill(p, r);
        return p;
    }

    @Override
    public void apply(StoreReceivingProfile p, Requests.ReceivingProfileRequest r) {
        fill(p, r);
    }

    private void fill(StoreReceivingProfile p, Requests.ReceivingProfileRequest r) {
        if (!r.dockAvailable()) {
            if (!r.liftgateRequired()) {
                throw new ApiException.BusinessRule("LIFTGATE_REQUIRED_WITHOUT_DOCK", "Without a dock, pallets come down on a liftgate:"
                        + " liftgateRequired must be true");
            }
            if (r.maxTrailerLengthFt() == null || r.maxTrailerLengthFt().compareTo(Rules.MAX_TRAILER_WITHOUT_DOCK_FT) > 0) {
                throw new ApiException.BusinessRule("TRAILER_TOO_LONG_WITHOUT_DOCK", "Without a dock the store is delivered from the kerb:"
                        + " maxTrailerLengthFt is required and at most " + Rules.MAX_TRAILER_WITHOUT_DOCK_FT + " ft");
            }
        }
        p.setMaxPalletsPerDelivery(r.maxPalletsPerDelivery());
        p.setMaxCasesPerDelivery(r.maxCasesPerDelivery());
        p.setMaxTrailerLengthFt(r.maxTrailerLengthFt());
        p.setDockAvailable(r.dockAvailable());
        p.setLiftgateRequired(r.liftgateRequired());
        p.setAppointmentRequired(r.appointmentRequired());
    }

    @Override
    protected void describe(StoreReceivingProfile p, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(p.getStoreId()));
        v.put("maxPalletsPerDelivery", p.getMaxPalletsPerDelivery());
        v.put("maxCasesPerDelivery", p.getMaxCasesPerDelivery());
        v.put("maxTrailerLengthFt", Rules.num(p.getMaxTrailerLengthFt()));
        v.put("dockAvailable", p.isDockAvailable());
        v.put("liftgateRequired", p.isLiftgateRequired());
        v.put("appointmentRequired", p.isAppointmentRequired());
    }

    @Override
    public List<GovernedEntity> parents(StoreReceivingProfile p) {
        return List.of(refs.storeById(p.getStoreId()));
    }

    @Override
    public String summary(StoreReceivingProfile p) {
        return refs.storeCode(p.getStoreId()) + " receiving limits";
    }
}
