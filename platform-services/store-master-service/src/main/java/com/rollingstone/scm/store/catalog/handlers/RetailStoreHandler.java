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
 * A store, addressed by its code. It stands on a STORE facility of enterprise-service (one store per facility, in the
 * facility's time zone) and is run by an organization there. Its status (PLANNED, OPEN, TEMP_CLOSED, CLOSED) is the
 * trading state; the record's own life cycle says whether the data is approved. An OPEN store is approved only with
 * opening hours and a supply source.
 */
@Component
public class RetailStoreHandler extends TypeHandler<RetailStore, Requests.StoreRequest> {

    private final RetailStore.Repository repository;
    private final StoreOperatingWindow.Repository windows;
    private final StoreSupplySource.Repository sources;
    private final StoreFulfillmentCapability.Repository capabilities;
    private final StoreServiceRegion.Repository regions;
    private final OwnerServices owners;
    private final StoreRefs refs;

    public RetailStoreHandler(RetailStore.Repository repository, StoreOperatingWindow.Repository windows, StoreSupplySource.Repository sources,
                              StoreFulfillmentCapability.Repository capabilities, StoreServiceRegion.Repository regions, OwnerServices owners,
                              StoreRefs refs) {
        this.repository = repository;
        this.windows = windows;
        this.sources = sources;
        this.capabilities = capabilities;
        this.regions = regions;
        this.owners = owners;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.STORE; }
    @Override public Class<Requests.StoreRequest> requestType() { return Requests.StoreRequest.class; }
    @Override public RetailStore.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("code", "Code", true, "Upper-case letters, digits, '.', '_' or '-'. Cannot change later.").fixed(),
                FieldSpec.text("name", "Name", true, "As shoppers know it, e.g. Chicago Loop"),
                FieldSpec.text("facilityCode", "Facility", true, "The STORE facility in enterprise-service, e.g. STORE-CHI-001").fixed(),
                FieldSpec.text("organizationCode", "Organization", true, "Who runs it, an organization in enterprise-service"),
                FieldSpec.ref("formatCode", "Format", MasterType.STORE_FORMAT, null),
                FieldSpec.text("timeZone", "Time zone", false, "IANA, e.g. America/Chicago; empty = the facility's").locked(),
                FieldSpec.of("openingDate", "Opening date", "DATE", false, "Required once OPEN"),
                FieldSpec.of("closingDate", "Closing date", "DATE", false, "Required once CLOSED"),
                FieldSpec.options("storeStatus", "Store status", List.of("PLANNED", "OPEN", "TEMP_CLOSED", "CLOSED"),
                        "Trading state; only OPEN stores take orders"));
    }

    @Override
    public RetailStore create(String tenantId, Requests.StoreRequest r) {
        if (r.code() == null || r.code().isBlank()) {
            throw new ApiException.BadRequest("CODE_REQUIRED", "code is required when creating a RetailStore");
        }
        if (repository.existsByTenantIdAndStoreCode(tenantId, r.code())) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "RetailStore '" + r.code() + "' already exists");
        }
        RetailStore s = new RetailStore(tenantId, r.code());
        String facility = r.facilityCode().trim();
        repository.findByTenantIdAndFacilityRef(tenantId, facility).ifPresent(o -> {
            throw new ApiException.Conflict("FACILITY_TAKEN", "Facility " + facility + " is already store " + o.getStoreCode()
                    + " (" + o.getLifecycleStatus() + "); one facility is one store");
        });
        owners.requireActive(tenantId, List.of(Ref.facility(facility, "facilityCode"), Ref.organization(r.organizationCode(), "organizationCode")));
        String zone = blank(r.timeZone()) ? null : Rules.timeZone(r.timeZone()).getId();
        Optional<OwnerServices.FacilityInfo> info = owners.facility(tenantId, facility);
        if (info.isPresent()) {
            if (!"STORE".equals(info.get().facilityTypeCode())) {
                throw new ApiException.BusinessRule("FACILITY_NOT_A_STORE", "Facility " + facility + " is a " + info.get().facilityTypeCode()
                        + " in enterprise-service; a store stands on a STORE facility");
            }
            String facilityZone = info.get().timeZone();
            if (zone == null) {
                zone = facilityZone;
            } else if (facilityZone != null && !facilityZone.equals(zone)) {
                throw new ApiException.BusinessRule("TIME_ZONE_MISMATCH", "Facility " + facility + " is in " + facilityZone + ", not " + zone
                        + "; leave timeZone empty to use the facility's");
            }
        }
        if (zone == null) {
            throw new ApiException.BusinessRule("TIME_ZONE_REQUIRED", "timeZone is required (the facility's could not be read)");
        }
        s.setFacilityRef(facility);
        s.setTimeZone(zone);
        s.setOrganizationRef(r.organizationCode().trim());
        fill(s, r);
        return s;
    }

    @Override
    public void apply(RetailStore s, Requests.StoreRequest r) {
        if (r.code() != null && !r.code().equals(s.getStoreCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a RetailStore can never change");
        }
        if (!r.facilityCode().trim().equals(s.getFacilityRef())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [facilityCode]. A store is its facility;"
                    + " close it and open a new store instead");
        }
        if (!blank(r.timeZone()) && !Rules.timeZone(r.timeZone()).getId().equals(s.getTimeZone())) {
            s.setTimeZone(Rules.timeZone(r.timeZone()).getId());
        }
        if (!r.organizationCode().trim().equals(s.getOrganizationRef())) {
            owners.requireActive(s.getTenantId(), List.of(Ref.organization(r.organizationCode(), "organizationCode")));
            s.setOrganizationRef(r.organizationCode().trim());
        }
        fill(s, r);
    }

    private void fill(RetailStore s, Requests.StoreRequest r) {
        RetailStore.StoreStatus status = Rules.oneOf(r.storeStatus(), RetailStore.StoreStatus.class, "storeStatus");
        if (r.openingDate() != null && r.closingDate() != null && r.closingDate().isBefore(r.openingDate())) {
            throw new ApiException.BusinessRule("INVALID_PERIOD", "closingDate (" + r.closingDate() + ") must not be before openingDate ("
                    + r.openingDate() + ")");
        }
        if ((status == RetailStore.StoreStatus.OPEN || status == RetailStore.StoreStatus.TEMP_CLOSED) && r.openingDate() == null) {
            throw new ApiException.BusinessRule("OPENING_DATE_REQUIRED", "An " + status + " store has an openingDate");
        }
        if (status == RetailStore.StoreStatus.CLOSED && r.closingDate() == null) {
            throw new ApiException.BusinessRule("CLOSING_DATE_REQUIRED", "A CLOSED store has a closingDate");
        }
        if (status == RetailStore.StoreStatus.PLANNED && r.closingDate() != null) {
            throw new ApiException.BusinessRule("CLOSING_DATE_NOT_ALLOWED", "A PLANNED store has no closingDate yet");
        }
        s.setFormatId(refs.format(s.getTenantId(), r.formatCode()).getId());
        s.setName(r.name().trim());
        s.setOpeningDate(r.openingDate());
        s.setClosingDate(r.closingDate());
        s.setStatus(status);
    }

    @Override
    protected void describe(RetailStore s, Map<String, Object> v) {
        v.put("code", s.getStoreCode());
        v.put("name", s.getName());
        v.put("facilityCode", s.getFacilityRef());
        v.put("organizationCode", s.getOrganizationRef());
        v.put("formatCode", refs.formatCode(s.getFormatId()));
        v.put("timeZone", s.getTimeZone());
        v.put("openingDate", s.getOpeningDate());
        v.put("closingDate", s.getClosingDate());
        v.put("storeStatus", s.getStatus() == null ? null : s.getStatus().name());
    }

    @Override
    public Optional<RetailStore> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndStoreCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<RetailStore> search(String tenantId, Lifecycle lifecycle, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, lifecycle, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("storeCode")));
    }

    @Override
    public String key(RetailStore s) {
        return s.getStoreCode();
    }

    @Override
    public String summary(RetailStore s) {
        return s.getStoreCode() + " - " + s.getName();
    }

    @Override
    public List<GovernedEntity> parents(RetailStore s) {
        return List.of(refs.formatById(s.getFormatId()));
    }

    @Override
    public void readyToActivate(RetailStore s) {
        if (s.getStatus() != RetailStore.StoreStatus.OPEN && s.getStatus() != RetailStore.StoreStatus.TEMP_CLOSED) {
            return;
        }
        boolean hours = windows.findByTenantIdAndStoreId(s.getTenantId(), s.getId()).stream()
                .anyMatch(w -> Rules.pendingOrActive(w) && w.getWindowType() == StoreOperatingWindow.WindowType.CUSTOMER);
        boolean source = sources.findByTenantIdAndStoreId(s.getTenantId(), s.getId()).stream().anyMatch(Rules::pendingOrActive);
        if (!hours || !source) {
            throw new ApiException.BusinessRule("STORE_NOT_READY", "Store " + s.getStoreCode() + " is " + s.getStatus() + " but has no"
                    + (hours ? "" : " customer opening hours") + (!hours && !source ? " and no" : "") + (source ? "" : " supply source")
                    + " (DRAFT is enough; they are approved after the store)");
        }
    }

    /** Stores taking orders cannot simply disappear: switch off their fulfillment capabilities and service regions first. */
    @Override
    public long activeDependents(RetailStore s) {
        return capabilities.findByTenantIdAndStoreId(s.getTenantId(), s.getId()).stream().filter(c -> c.isActive() && c.isEnabled()).count()
                + regions.findByTenantIdAndStoreId(s.getTenantId(), s.getId()).stream().filter(GovernedEntity::isActive).count();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
