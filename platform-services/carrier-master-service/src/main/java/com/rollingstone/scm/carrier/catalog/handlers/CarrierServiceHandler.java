package com.rollingstone.scm.carrier.catalog.handlers;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.DetailHandler;
import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.Lookups;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierLane;
import com.rollingstone.scm.carrier.model.CarrierService;
import com.rollingstone.scm.carrier.model.CarrierService.Mode;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * A service level a carrier sells, with the transit range it promises. The mode must fit the carrier (a parcel carrier
 * does not sell FTL: MODE_NOT_OFFERED). Every carrier lane of the service must stay inside its transit range.
 */
@Component
public class CarrierServiceHandler extends DetailHandler<CarrierService, Requests.CarrierServiceRequest> {

    private final CarrierService.Repository repository;
    private final CarrierLane.Repository carrierLanes;
    private final CarrierRefs refs;

    public CarrierServiceHandler(Lookups lookups, CarrierService.Repository repository, CarrierLane.Repository carrierLanes, CarrierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.carrierLanes = carrierLanes;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.CARRIER_SERVICE; }
    @Override public Class<Requests.CarrierServiceRequest> requestType() { return Requests.CarrierServiceRequest.class; }
    @Override public CarrierService.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.text("serviceCode", "Service code", true, "e.g. LTL-STD, GROUND, FTL-REEFER").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.options("mode", "Mode", List.of("PARCEL", "LTL", "FTL", "OCEAN", "AIR", "RAIL", "COURIER"), null).fixed(),
                FieldSpec.number("minTransitDays", "Min transit (days)", true, "Working days"),
                FieldSpec.number("maxTransitDays", "Max transit (days)", true, "Working days; every lane's transit must lie in the range"),
                FieldSpec.bool("trackingSupported", "Tracking", "Status updates (EDI 214 / API) are sent"));
    }

    @Override
    public CarrierService create(String tenantId, Requests.CarrierServiceRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        String code = r.serviceCode().trim().toUpperCase(Locale.ROOT);
        repository.findByTenantIdAndCarrierIdAndServiceCode(tenantId, carrier.getId(), code).ifPresent(o -> {
            throw new ApiException.Conflict("SERVICE_CODE_EXISTS", "Carrier " + carrier.getCarrierCode() + " already has a service " + code + " (#" + o.getId() + ")");
        });
        Mode mode = Rules.oneOf(r.mode(), Mode.class, "mode");
        if (!Rules.modeOffered(carrier.getCarrierType(), mode)) {
            throw new ApiException.BusinessRule("MODE_NOT_OFFERED", "A " + carrier.getCarrierType() + " carrier does not sell " + mode
                    + " services (" + carrier.getCarrierCode() + ")");
        }
        CarrierService s = new CarrierService(tenantId);
        s.setCarrierId(carrier.getId());
        s.setServiceCode(code);
        s.setMode(mode);
        fill(s, r);
        return s;
    }

    @Override
    public void apply(CarrierService s, Requests.CarrierServiceRequest r) {
        if (Rules.oneOf(r.mode(), Mode.class, "mode") != s.getMode()) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [mode]. Create another service");
        }
        fill(s, r);
        List<String> outside = carrierLanes.findByTenantIdAndServiceId(s.getTenantId(), s.getId()).stream()
                .filter(l -> Rules.live(l) && (l.getTransitDays() < r.minTransitDays() || l.getTransitDays() > r.maxTransitDays()))
                .map(l -> refs.laneCode(l.getLaneId()) + " (" + l.getTransitDays() + " days)").toList();
        if (!outside.isEmpty()) {
            throw new ApiException.BusinessRule("TRANSIT_OUTSIDE_SERVICE", "These lanes of the service would fall outside "
                    + r.minTransitDays() + "-" + r.maxTransitDays() + " days: " + String.join(", ", outside));
        }
    }

    private void fill(CarrierService s, Requests.CarrierServiceRequest r) {
        if (r.maxTransitDays() < r.minTransitDays()) {
            throw new ApiException.BusinessRule("INVALID_TRANSIT_RANGE", "maxTransitDays (" + r.maxTransitDays() + ") must not be below"
                    + " minTransitDays (" + r.minTransitDays() + ")");
        }
        s.setName(r.name().trim());
        s.setMinTransitDays(r.minTransitDays());
        s.setMaxTransitDays(r.maxTransitDays());
        s.setTrackingSupported(r.trackingSupported());
    }

    @Override
    protected void describe(CarrierService s, Map<String, Object> v) {
        v.put("carrierCode", refs.carrierCode(s.getCarrierId()));
        v.put("serviceCode", s.getServiceCode());
        v.put("name", s.getName());
        v.put("mode", s.getMode().name());
        v.put("minTransitDays", s.getMinTransitDays());
        v.put("maxTransitDays", s.getMaxTransitDays());
        v.put("trackingSupported", s.isTrackingSupported());
    }

    @Override
    public List<GovernedEntity> parents(CarrierService s) {
        return List.of(refs.carrierById(s.getCarrierId()));
    }

    @Override
    public long activeDependents(CarrierService s) {
        return carrierLanes.findByTenantIdAndServiceId(s.getTenantId(), s.getId()).stream().filter(GovernedEntity::isActive).count();
    }

    @Override
    public String summary(CarrierService s) {
        return refs.carrierCode(s.getCarrierId()) + " " + s.getServiceCode() + " (" + s.getMode() + ")";
    }
}
