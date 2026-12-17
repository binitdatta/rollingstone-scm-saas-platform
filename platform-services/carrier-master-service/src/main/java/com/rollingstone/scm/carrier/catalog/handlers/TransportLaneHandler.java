package com.rollingstone.scm.carrier.catalog.handlers;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.catalog.TypeHandler;
import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.CarrierLane;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.carrier.model.TransportLane;
import com.rollingstone.scm.carrier.model.TransportZone;

/**
 * A transport lane, addressed by its code: from an origin zone to a destination zone (a direction: CHI-COL is not
 * COL-CHI). One lane per zone pair (LANE_EXISTS). Its distance prices DISTANCE rate cards.
 */
@Component
public class TransportLaneHandler extends TypeHandler<TransportLane, Requests.TransportLaneRequest> {

    private final TransportLane.Repository repository;
    private final CarrierLane.Repository carrierLanes;
    private final CarrierRefs refs;

    public TransportLaneHandler(TransportLane.Repository repository, CarrierLane.Repository carrierLanes, CarrierRefs refs) {
        this.repository = repository;
        this.carrierLanes = carrierLanes;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.TRANSPORT_LANE; }
    @Override public Class<Requests.TransportLaneRequest> requestType() { return Requests.TransportLaneRequest.class; }
    @Override public TransportLane.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("code", "Code", true, "e.g. CHI-COL. Cannot change later.").fixed(),
                FieldSpec.ref("originZoneCode", "From zone", MasterType.TRANSPORT_ZONE, null).fixed(),
                FieldSpec.ref("destinationZoneCode", "To zone", MasterType.TRANSPORT_ZONE, null).fixed(),
                FieldSpec.decimal("distanceKm", "Distance (km)", false, "Road distance; needed by DISTANCE rate cards"));
    }

    @Override
    public TransportLane create(String tenantId, Requests.TransportLaneRequest r) {
        if (r.code() == null || r.code().isBlank()) {
            throw new ApiException.BadRequest("CODE_REQUIRED", "code is required when creating a TransportLane");
        }
        if (repository.existsByTenantIdAndLaneCode(tenantId, r.code())) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "TransportLane '" + r.code() + "' already exists");
        }
        TransportZone from = refs.zone(tenantId, r.originZoneCode(), "originZoneCode");
        TransportZone to = refs.zone(tenantId, r.destinationZoneCode(), "destinationZoneCode");
        repository.findByTenantIdAndOriginZoneIdAndDestinationZoneId(tenantId, from.getId(), to.getId()).stream().filter(Rules::live)
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("LANE_EXISTS", "Lane " + o.getLaneCode() + " already runs from " + from.getZoneCode()
                            + " to " + to.getZoneCode());
                });
        TransportLane l = new TransportLane(tenantId, r.code());
        l.setOriginZoneId(from.getId());
        l.setDestinationZoneId(to.getId());
        l.setDistanceKm(r.distanceKm());
        return l;
    }

    @Override
    public void apply(TransportLane l, Requests.TransportLaneRequest r) {
        if (r.code() != null && !r.code().equals(l.getLaneCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a TransportLane can never change");
        }
        if (!refs.zoneCode(l.getOriginZoneId()).equalsIgnoreCase(r.originZoneCode().trim())
                || !refs.zoneCode(l.getDestinationZoneId()).equalsIgnoreCase(r.destinationZoneCode().trim())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [originZoneCode, destinationZoneCode]."
                    + " A lane is its two zones; create another lane");
        }
        l.setDistanceKm(r.distanceKm());
    }

    @Override
    protected void describe(TransportLane l, Map<String, Object> v) {
        v.put("code", l.getLaneCode());
        v.put("originZoneCode", refs.zoneCode(l.getOriginZoneId()));
        v.put("destinationZoneCode", refs.zoneCode(l.getDestinationZoneId()));
        v.put("distanceKm", Rules.num(l.getDistanceKm()));
    }

    @Override
    public Optional<TransportLane> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndLaneCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<TransportLane> search(String tenantId, Lifecycle lifecycle, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, lifecycle, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("laneCode")));
    }

    @Override
    public String key(TransportLane l) {
        return l.getLaneCode();
    }

    @Override
    public String summary(TransportLane l) {
        return l.getLaneCode() + ": " + refs.zoneCode(l.getOriginZoneId()) + " -> " + refs.zoneCode(l.getDestinationZoneId());
    }

    @Override
    public List<GovernedEntity> parents(TransportLane l) {
        return List.of(refs.zoneById(l.getOriginZoneId()), refs.zoneById(l.getDestinationZoneId()));
    }

    @Override
    public long activeDependents(TransportLane l) {
        return carrierLanes.findByTenantIdAndLaneId(l.getTenantId(), l.getId()).stream().filter(GovernedEntity::isActive).count();
    }
}
