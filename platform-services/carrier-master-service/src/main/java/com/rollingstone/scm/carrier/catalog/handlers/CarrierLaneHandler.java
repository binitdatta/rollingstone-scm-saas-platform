package com.rollingstone.scm.carrier.catalog.handlers;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.DetailHandler;
import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.Lookups;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierCapacityCommitment;
import com.rollingstone.scm.carrier.model.CarrierLane;
import com.rollingstone.scm.carrier.model.CarrierService;
import com.rollingstone.scm.carrier.model.FreightRateCard;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.model.TransportLane;

/**
 * A carrier's service on a lane for a period: its transit time (inside the service's range) and the tenant's preference
 * (priority 1 = first choice). Periods of the same carrier, service and lane may not overlap.
 */
@Component
public class CarrierLaneHandler extends DetailHandler<CarrierLane, Requests.CarrierLaneRequest> {

    private final CarrierLane.Repository repository;
    private final FreightRateCard.Repository rateCards;
    private final CarrierCapacityCommitment.Repository commitments;
    private final CarrierRefs refs;

    public CarrierLaneHandler(Lookups lookups, CarrierLane.Repository repository, FreightRateCard.Repository rateCards,
                              CarrierCapacityCommitment.Repository commitments, CarrierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.rateCards = rateCards;
        this.commitments = commitments;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.CARRIER_LANE; }
    @Override public Class<Requests.CarrierLaneRequest> requestType() { return Requests.CarrierLaneRequest.class; }
    @Override public CarrierLane.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.text("serviceCode", "Service", true, "e.g. LTL-STD").fixed(),
                FieldSpec.ref("laneCode", "Lane", MasterType.TRANSPORT_LANE, null).fixed(),
                FieldSpec.number("transitDays", "Transit (working days)", true, "Inside the service's min-max range"),
                FieldSpec.number("priority", "Priority", true, "1 = our first choice on this lane"),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open"));
    }

    @Override
    public CarrierLane create(String tenantId, Requests.CarrierLaneRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        CarrierService service = refs.service(carrier, r.serviceCode());
        TransportLane lane = refs.lane(tenantId, r.laneCode());
        CarrierLane l = new CarrierLane(tenantId);
        l.setCarrierId(carrier.getId());
        l.setServiceId(service.getId());
        l.setLaneId(lane.getId());
        fill(l, r);
        return l;
    }

    @Override
    public void apply(CarrierLane l, Requests.CarrierLaneRequest r) {
        fill(l, r);
        List<String> outside = commitments.findByTenantIdAndCarrierLaneId(l.getTenantId(), l.getId()).stream()
                .filter(c -> Rules.live(c) && !Rules.covers(r.validFrom(), r.validTo(), c.getCapacityDate()))
                .map(c -> c.getCapacityDate().toString()).sorted().toList();
        if (!outside.isEmpty()) {
            throw new ApiException.BusinessRule("COMMITMENTS_OUTSIDE_VALIDITY", "Capacity is committed on this lane on " + String.join(", ", outside)
                    + ", outside the new period; archive those commitments first");
        }
    }

    private void fill(CarrierLane l, Requests.CarrierLaneRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        CarrierService service = refs.serviceById(l.getServiceId());
        if (r.transitDays() < service.getMinTransitDays() || r.transitDays() > service.getMaxTransitDays()) {
            throw new ApiException.BusinessRule("TRANSIT_OUTSIDE_SERVICE", "Service " + service.getServiceCode() + " promises "
                    + service.getMinTransitDays() + "-" + service.getMaxTransitDays() + " days; " + r.transitDays() + " is outside");
        }
        repository.findByTenantIdAndCarrierId(l.getTenantId(), l.getCarrierId()).stream()
                .filter(o -> !o.getId().equals(l.getId()) && o.getServiceId().equals(l.getServiceId())
                        && o.getLaneId().equals(l.getLaneId()) && (o.getValidFrom().equals(r.validFrom())
                        || Rules.live(o) && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo())))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("CARRIER_LANE_OVERLAP", refs.carrierLaneLabel(o.getId()) + " already runs " + o.getValidFrom()
                            + " to " + (o.getValidTo() == null ? "open" : o.getValidTo()) + " (#" + o.getId() + "); end it first");
                });
        l.setTransitDays(r.transitDays());
        l.setPriority(r.priority());
        l.setValidFrom(r.validFrom());
        l.setValidTo(r.validTo());
    }

    @Override
    protected void describe(CarrierLane l, Map<String, Object> v) {
        TransportLane lane = refs.laneById(l.getLaneId());
        v.put("carrierCode", refs.carrierCode(l.getCarrierId()));
        v.put("serviceCode", refs.serviceCode(l.getServiceId()));
        v.put("laneCode", lane.getLaneCode());
        v.put("originZoneCode", refs.zoneCode(lane.getOriginZoneId()));
        v.put("destinationZoneCode", refs.zoneCode(lane.getDestinationZoneId()));
        v.put("transitDays", l.getTransitDays());
        v.put("priority", l.getPriority());
        v.put("validFrom", l.getValidFrom());
        v.put("validTo", l.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(CarrierLane l) {
        return List.of(refs.carrierById(l.getCarrierId()), refs.serviceById(l.getServiceId()), refs.laneById(l.getLaneId()));
    }

    @Override
    public long activeDependents(CarrierLane l) {
        return rateCards.findByTenantIdAndCarrierLaneId(l.getTenantId(), l.getId()).stream().filter(GovernedEntity::isActive).count()
                + commitments.findByTenantIdAndCarrierLaneId(l.getTenantId(), l.getId()).stream().filter(GovernedEntity::isActive).count();
    }

    @Override
    public String summary(CarrierLane l) {
        return refs.carrierLaneLabel(l.getId());
    }
}
