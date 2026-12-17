package com.rollingstone.scm.carrier.catalog.handlers;

import java.util.Locale;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.AccessorialType;
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierContract;
import com.rollingstone.scm.carrier.model.CarrierLane;
import com.rollingstone.scm.carrier.model.CarrierService;
import com.rollingstone.scm.carrier.model.EquipmentType;
import com.rollingstone.scm.carrier.model.FreightRateCard;
import com.rollingstone.scm.carrier.model.FuelSurchargeSchedule;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.carrier.model.TransportLane;
import com.rollingstone.scm.carrier.model.TransportZone;

/**
 * Resolves the references between carrier records: codes (and numbers) on the way in, back to codes on the way out.
 * Unknown references are 422 UNKNOWN_REFERENCE; a new reference to an ARCHIVED record is 422 REFERENCE_ARCHIVED.
 */
@Component
public class CarrierRefs {

    private final Carrier.Repository carriers;
    private final CarrierService.Repository services;
    private final CarrierContract.Repository contracts;
    private final CarrierLane.Repository carrierLanes;
    private final FreightRateCard.Repository rateCards;
    private final FuelSurchargeSchedule.Repository schedules;
    private final TransportZone.Repository zones;
    private final TransportLane.Repository lanes;
    private final EquipmentType.Repository equipmentTypes;
    private final AccessorialType.Repository accessorials;

    public CarrierRefs(Carrier.Repository carriers, CarrierService.Repository services, CarrierContract.Repository contracts,
                       CarrierLane.Repository carrierLanes, FreightRateCard.Repository rateCards, FuelSurchargeSchedule.Repository schedules,
                       TransportZone.Repository zones, TransportLane.Repository lanes, EquipmentType.Repository equipmentTypes,
                       AccessorialType.Repository accessorials) {
        this.carriers = carriers;
        this.services = services;
        this.contracts = contracts;
        this.carrierLanes = carrierLanes;
        this.rateCards = rateCards;
        this.schedules = schedules;
        this.zones = zones;
        this.lanes = lanes;
        this.equipmentTypes = equipmentTypes;
        this.accessorials = accessorials;
    }

    // ------------------------------------------------------------------ in: code -> record

    public Carrier carrier(String tenantId, String code) {
        return usable(carriers.findByTenantIdAndCarrierCode(tenantId, norm(code)), "carrierCode", "no carrier " + code);
    }

    public CarrierService service(Carrier c, String serviceCode) {
        return usable(services.findByTenantIdAndCarrierIdAndServiceCode(c.getTenantId(), c.getId(), norm(serviceCode)), "serviceCode",
                "carrier " + c.getCarrierCode() + " has no service " + serviceCode);
    }

    public CarrierContract contract(Carrier c, String contractNumber) {
        return usable(contracts.findByTenantIdAndCarrierIdAndContractNumber(c.getTenantId(), c.getId(), contractNumber.trim()), "contractNumber",
                "carrier " + c.getCarrierCode() + " has no contract " + contractNumber);
    }

    public CarrierLane carrierLane(String tenantId, Long id) {
        return usable(carrierLanes.findByTenantIdAndId(tenantId, id), "carrierLaneId", "no carrier lane #" + id);
    }

    public FreightRateCard rateCard(String tenantId, Long id) {
        return usable(rateCards.findByTenantIdAndId(tenantId, id), "rateCardId", "no rate card #" + id);
    }

    public FuelSurchargeSchedule schedule(String tenantId, Long id) {
        return usable(schedules.findByTenantIdAndId(tenantId, id), "scheduleId", "no fuel surcharge schedule #" + id);
    }

    public TransportZone zone(String tenantId, String code, String field) {
        return usable(zones.findByTenantIdAndZoneCode(tenantId, norm(code)), field, "no transport zone " + code);
    }

    public TransportLane lane(String tenantId, String code) {
        return usable(lanes.findByTenantIdAndLaneCode(tenantId, norm(code)), "laneCode", "no transport lane " + code);
    }

    public EquipmentType equipmentType(String tenantId, String code) {
        return usable(equipmentTypes.findByTenantIdAndCode(tenantId, norm(code)), "equipmentTypeCode", "no equipment type " + code);
    }

    public AccessorialType accessorial(String tenantId, String code) {
        return usable(accessorials.findByTenantIdAndCode(tenantId, norm(code)), "accessorialCode", "no accessorial type " + code);
    }

    // ------------------------------------------------------------------ out: id -> record / code

    public Carrier carrierById(Long id) { return carriers.findById(id).orElseThrow(); }
    public CarrierService serviceById(Long id) { return services.findById(id).orElseThrow(); }
    public CarrierContract contractById(Long id) { return contracts.findById(id).orElseThrow(); }
    public CarrierLane carrierLaneById(Long id) { return carrierLanes.findById(id).orElseThrow(); }
    public FreightRateCard rateCardById(Long id) { return rateCards.findById(id).orElseThrow(); }
    public FuelSurchargeSchedule scheduleById(Long id) { return schedules.findById(id).orElseThrow(); }
    public TransportZone zoneById(Long id) { return zones.findById(id).orElseThrow(); }
    public TransportLane laneById(Long id) { return lanes.findById(id).orElseThrow(); }
    public EquipmentType equipmentTypeById(Long id) { return equipmentTypes.findById(id).orElseThrow(); }
    public AccessorialType accessorialById(Long id) { return accessorials.findById(id).orElseThrow(); }

    public String carrierCode(Long id) { return id == null ? null : carriers.findById(id).map(Carrier::getCarrierCode).orElse("#" + id); }
    public String serviceCode(Long id) { return id == null ? null : services.findById(id).map(CarrierService::getServiceCode).orElse("#" + id); }
    public String contractNumber(Long id) { return id == null ? null : contracts.findById(id).map(CarrierContract::getContractNumber).orElse("#" + id); }
    public String zoneCode(Long id) { return id == null ? null : zones.findById(id).map(TransportZone::getZoneCode).orElse("#" + id); }
    public String laneCode(Long id) { return id == null ? null : lanes.findById(id).map(TransportLane::getLaneCode).orElse("#" + id); }
    public String equipmentTypeCode(Long id) { return id == null ? null : equipmentTypes.findById(id).map(EquipmentType::getCode).orElse("#" + id); }
    public String accessorialCode(Long id) { return id == null ? null : accessorials.findById(id).map(AccessorialType::getCode).orElse("#" + id); }

    /** "GLF LTL-STD CHI-COL" - a carrier lane as people say it. */
    public String carrierLaneLabel(Long id) {
        return carrierLanes.findById(id).map(l -> carrierCode(l.getCarrierId()) + " " + serviceCode(l.getServiceId()) + " " + laneCode(l.getLaneId()))
                .orElse("#" + id);
    }

    // ------------------------------------------------------------------ helpers

    public static ApiException unknown(String field, String why) {
        return new ApiException.BusinessRule("UNKNOWN_REFERENCE", field + ": " + why);
    }

    private static <E extends GovernedEntity> E usable(Optional<E> found, String field, String missing) {
        E e = found.orElseThrow(() -> unknown(field, missing + " in this tenant"));
        if (e.getLifecycleStatus() == Lifecycle.ARCHIVED) {
            throw new ApiException.BusinessRule("REFERENCE_ARCHIVED", field + ": " + e.getClass().getSimpleName() + " #" + e.getId() + " is archived");
        }
        return e;
    }

    private static String norm(String code) {
        return code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
    }
}
