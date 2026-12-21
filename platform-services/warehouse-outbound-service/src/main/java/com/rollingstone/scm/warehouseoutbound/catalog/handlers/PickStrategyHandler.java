package com.rollingstone.scm.warehouseoutbound.catalog.handlers;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouseoutbound.catalog.FieldSpec;
import com.rollingstone.scm.warehouseoutbound.catalog.MasterType;
import com.rollingstone.scm.warehouseoutbound.catalog.Requests.PickStrategyRequest;
import com.rollingstone.scm.warehouseoutbound.catalog.TypeHandler;
import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;
import com.rollingstone.scm.warehouseoutbound.model.PickStrategy;
import com.rollingstone.scm.warehouseoutbound.picking.PickRun;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantRegistry;

/**
 * Pick strategies: how a released outbound order is cut into pick work, what pickers fill, and where picked containers
 * go by default. The facility is checked with enterprise-service and the staging location with warehouse-config-service
 * (it must be in that facility and usable); neither is in the platform template, because they belong to a tenant. A
 * strategy with open pick runs cannot be deactivated (IN_USE).
 */
@Component
public class PickStrategyHandler extends TypeHandler<PickStrategy, PickStrategyRequest> {

    static final EnumSet<PickRun.Status> OPEN_RUNS = EnumSet.of(PickRun.Status.OPEN, PickRun.Status.IN_PROGRESS);

    private final PickStrategy.Repository repository;
    private final PickRun.Repository runs;
    private final RemoteServices remote;

    public PickStrategyHandler(PickStrategy.Repository repository, PickRun.Repository runs, RemoteServices remote) {
        this.repository = repository;
        this.runs = runs;
        this.remote = remote;
    }

    @Override public MasterType type() { return MasterType.PICK_STRATEGY; }
    @Override public Class<PickStrategyRequest> requestType() { return PickStrategyRequest.class; }
    @Override public GovernedRepository<PickStrategy> repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("code", "Strategy code", true, "e.g. DISCRETE, DC-CHI-DISCRETE. Cannot change later.").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.text("facilityCode", "Facility", false,
                        "Facility code in enterprise data; empty = every facility. A strategy for the order's facility wins."),
                FieldSpec.text("method", "Method", true, String.join(", ", PickStrategy.METHODS)
                        + " (one outbound order per pick run, one pick work per source location)"),
                FieldSpec.text("containerType", "Container type", true, String.join(", ", PickStrategy.CONTAINER_TYPES)),
                FieldSpec.text("stagingLocation", "Staging location", false,
                        "Location barcode in warehouse-config where picked containers are handed off by default; needs a facility."));
    }

    @Override
    public PickStrategy create(String tenantId, PickStrategyRequest r) {
        String code = r.code().trim().toUpperCase(Locale.ROOT);
        if (repository.existsByTenantIdAndCode(tenantId, code)) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "PickStrategy '" + code + "' already exists");
        }
        PickStrategy s = new PickStrategy(tenantId, code);
        apply(s, r);
        return s;
    }

    @Override
    public void apply(PickStrategy s, PickStrategyRequest r) {
        if (r.code() != null && !r.code().trim().toUpperCase(Locale.ROOT).equals(s.getCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a PickStrategy can never change");
        }
        String method = r.method().trim().toUpperCase(Locale.ROOT);
        if (!PickStrategy.METHODS.contains(method)) {
            throw new ApiException.BusinessRule("UNKNOWN_METHOD", "method must be one of " + PickStrategy.METHODS
                    + " (zone and batch picking come with waves)");
        }
        String container = r.containerType().trim().toUpperCase(Locale.ROOT);
        if (!PickStrategy.CONTAINER_TYPES.contains(container)) {
            throw new ApiException.BusinessRule("UNKNOWN_CONTAINER_TYPE", "containerType must be one of " + PickStrategy.CONTAINER_TYPES);
        }
        String facility = blank(r.facilityCode());
        String staging = blank(r.stagingLocation());
        boolean template = TenantRegistry.PLATFORM.equals(s.getTenantId());
        if (template && (facility != null || staging != null)) {
            throw new ApiException.BusinessRule("NO_FACILITY_IN_TEMPLATE",
                    "facilityCode, stagingLocation: facilities and locations belong to a tenant; set them on the tenant's own strategy");
        }
        if (staging != null && facility == null) {
            throw new ApiException.BusinessRule("STAGING_NEEDS_FACILITY", "stagingLocation: name the facility the location is in (facilityCode)");
        }
        if (facility != null) {
            remote.requireFacility(s.getTenantId(), facility, "facilityCode");
        }
        if (staging != null) {
            remote.location(s.getTenantId(), facility, staging, "stagingLocation");
        }
        s.setName(r.name().trim());
        s.setFacilityRef(facility);
        s.setMethod(method);
        s.setContainerType(container);
        s.setStagingLocationRef(staging);
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? null : v.trim().toUpperCase(Locale.ROOT);
    }

    @Override
    protected void describe(PickStrategy s, Map<String, Object> v) {
        v.put("code", s.getCode());
        v.put("name", s.getName());
        v.put("facilityCode", s.getFacilityRef());
        v.put("method", s.getMethod());
        v.put("containerType", s.getContainerType());
        v.put("stagingLocation", s.getStagingLocationRef());
    }

    @Override
    public Optional<PickStrategy> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<PickStrategy> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, status, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("code")));
    }

    @Override public String key(PickStrategy s) { return s.getCode(); }

    @Override
    public String summary(PickStrategy s) {
        return s.getCode() + " - " + s.getName() + (s.getFacilityRef() == null ? "" : " (" + s.getFacilityRef() + ")");
    }

    @Override
    public long activeDependents(PickStrategy s) {
        return runs.countByTenantIdAndStrategyIdAndStatusIn(s.getTenantId(), s.getId(), OPEN_RUNS);
    }
}
