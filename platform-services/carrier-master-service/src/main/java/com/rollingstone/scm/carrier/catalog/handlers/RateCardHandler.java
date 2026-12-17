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
import com.rollingstone.scm.carrier.model.CarrierContract;
import com.rollingstone.scm.carrier.model.CarrierLane;
import com.rollingstone.scm.carrier.model.FreightRateCard;
import com.rollingstone.scm.carrier.model.FreightRateCard.RateBasis;
import com.rollingstone.scm.carrier.model.FreightRateTier;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * The line-haul price of a carrier lane under a contract, for a period inside the contract, in the contract's currency.
 * Its basis says what the tiers' unit rate multiplies: FLAT and ZONE a shipment, WEIGHT kilograms, DISTANCE the lane's
 * kilometres, PALLET pallets. One rate card per carrier lane at a time.
 */
@Component
public class RateCardHandler extends DetailHandler<FreightRateCard, Requests.RateCardRequest> {

    private final FreightRateCard.Repository repository;
    private final FreightRateTier.Repository tiers;
    private final CarrierRefs refs;

    public RateCardHandler(Lookups lookups, FreightRateCard.Repository repository, FreightRateTier.Repository tiers, CarrierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.tiers = tiers;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.RATE_CARD; }
    @Override public Class<Requests.RateCardRequest> requestType() { return Requests.RateCardRequest.class; }
    @Override public FreightRateCard.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.text("contractNumber", "Contract", true, null).fixed(),
                FieldSpec.number("carrierLaneId", "Carrier lane (id)", true, "A lane of the same carrier").fixed(),
                FieldSpec.text("rateCode", "Rate code", true, "e.g. LTL-CHI-COL-26").fixed(),
                FieldSpec.options("rateBasis", "Basis", List.of("FLAT", "WEIGHT", "DISTANCE", "PALLET", "ZONE"),
                        "What the tiers' unit rate multiplies; DISTANCE needs the lane's distance").fixed(),
                FieldSpec.text("currencyCode", "Currency", true, "The contract's currency").locked(),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, "Inside the contract"),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Empty = until the contract ends"));
    }

    @Override
    public FreightRateCard create(String tenantId, Requests.RateCardRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        CarrierContract contract = refs.contract(carrier, r.contractNumber());
        CarrierLane lane = refs.carrierLane(tenantId, r.carrierLaneId());
        if (!lane.getCarrierId().equals(carrier.getId())) {
            throw new ApiException.BusinessRule("LANE_NOT_OF_CARRIER", "Carrier lane #" + lane.getId() + " (" + refs.carrierLaneLabel(lane.getId())
                    + ") belongs to another carrier than " + carrier.getCarrierCode());
        }
        String code = r.rateCode().trim().toUpperCase(Locale.ROOT);
        repository.findByTenantIdAndContractId(tenantId, contract.getId()).stream().filter(o -> o.getRateCode().equals(code)).findFirst()
                .ifPresent(o -> {
                    throw new ApiException.Conflict("RATE_CODE_EXISTS", "Contract " + contract.getContractNumber() + " already has rate card " + code + " (#" + o.getId() + ")");
                });
        RateBasis basis = Rules.oneOf(r.rateBasis(), RateBasis.class, "rateBasis");
        if (basis == RateBasis.DISTANCE && refs.laneById(lane.getLaneId()).getDistanceKm() == null) {
            throw new ApiException.BusinessRule("DISTANCE_UNKNOWN", "Lane " + refs.laneCode(lane.getLaneId()) + " has no distance: give it"
                    + " distanceKm before pricing it by DISTANCE");
        }
        FreightRateCard c = new FreightRateCard(tenantId);
        c.setCarrierId(carrier.getId());
        c.setContractId(contract.getId());
        c.setCarrierLaneId(lane.getId());
        c.setRateCode(code);
        c.setRateBasis(basis);
        fill(c, r, contract);
        return c;
    }

    @Override
    public void apply(FreightRateCard c, Requests.RateCardRequest r) {
        fill(c, r, refs.contractById(c.getContractId()));
    }

    private void fill(FreightRateCard c, Requests.RateCardRequest r, CarrierContract contract) {
        Rules.period(r.validFrom(), r.validTo());
        if (!r.currencyCode().equals(contract.getCurrencyCode())) {
            throw new ApiException.BusinessRule("CURRENCY_MISMATCH", "Contract " + contract.getContractNumber() + " is in "
                    + contract.getCurrencyCode() + "; its rate cards are too (not " + r.currencyCode() + ")");
        }
        java.time.LocalDate to = r.validTo() == null ? contract.getValidTo() : r.validTo();
        if (!Rules.within(r.validFrom(), to, contract.getValidFrom(), contract.getValidTo())) {
            throw new ApiException.BusinessRule("RATE_OUTSIDE_CONTRACT", "Contract " + contract.getContractNumber() + " runs "
                    + contract.getValidFrom() + " to " + contract.getValidTo() + "; " + r.validFrom() + " to " + to + " is outside");
        }
        repository.findByTenantIdAndCarrierLaneId(c.getTenantId(), c.getCarrierLaneId()).stream()
                .filter(o -> !o.getId().equals(c.getId()) && Rules.live(o) && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), to))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("RATE_CARD_OVERLAP", refs.carrierLaneLabel(c.getCarrierLaneId()) + " is already priced by "
                            + o.getRateCode() + " from " + o.getValidFrom() + " to " + o.getValidTo() + " (#" + o.getId() + ")");
                });
        c.setCurrencyCode(r.currencyCode());
        c.setValidFrom(r.validFrom());
        c.setValidTo(to);
    }

    @Override
    public void readyToActivate(FreightRateCard c) {
        if (tiers.findByTenantIdAndRateCardId(c.getTenantId(), c.getId()).stream().noneMatch(Rules::pendingOrActive)) {
            throw new ApiException.BusinessRule("RATE_CARD_HAS_NO_TIERS", "Rate card " + c.getRateCode() + " has no tiers: add at least one"
                    + " (lower bound 0, no upper bound for a single price)");
        }
    }

    @Override
    public long activeDependents(FreightRateCard c) {
        return tiers.findByTenantIdAndRateCardId(c.getTenantId(), c.getId()).stream().filter(GovernedEntity::isActive).count();
    }

    @Override
    protected void describe(FreightRateCard c, Map<String, Object> v) {
        v.put("carrierCode", refs.carrierCode(c.getCarrierId()));
        v.put("contractNumber", refs.contractNumber(c.getContractId()));
        v.put("carrierLaneId", c.getCarrierLaneId());
        v.put("carrierLane", refs.carrierLaneLabel(c.getCarrierLaneId()));
        v.put("rateCode", c.getRateCode());
        v.put("rateBasis", c.getRateBasis().name());
        v.put("currencyCode", c.getCurrencyCode());
        v.put("validFrom", c.getValidFrom());
        v.put("validTo", c.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(FreightRateCard c) {
        return List.of(refs.contractById(c.getContractId()), refs.carrierLaneById(c.getCarrierLaneId()));
    }

    @Override
    public String summary(FreightRateCard c) {
        return c.getRateCode() + " (" + c.getRateBasis() + ", " + refs.carrierLaneLabel(c.getCarrierLaneId()) + ")";
    }
}
