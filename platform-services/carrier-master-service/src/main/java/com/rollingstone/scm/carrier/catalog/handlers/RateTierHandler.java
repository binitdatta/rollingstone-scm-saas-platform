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
import com.rollingstone.scm.carrier.model.FreightRateCard;
import com.rollingstone.scm.carrier.model.FreightRateTier;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * A band of a rate card: from lowerBound up to (not including) upperBound of the quantity that picks the band - kg for
 * WEIGHT, ZONE and FLAT, km for DISTANCE, pallets for PALLET. The charge is unitRate x quantity for WEIGHT, DISTANCE and
 * PALLET, and unitRate itself for FLAT and ZONE (a price per weight bracket); never less than minimumCharge. Bands of a
 * card may touch but not overlap.
 */
@Component
public class RateTierHandler extends DetailHandler<FreightRateTier, Requests.RateTierRequest> {

    private final FreightRateTier.Repository repository;
    private final CarrierRefs refs;

    public RateTierHandler(Lookups lookups, FreightRateTier.Repository repository, CarrierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.RATE_TIER; }
    @Override public Class<Requests.RateTierRequest> requestType() { return Requests.RateTierRequest.class; }
    @Override public FreightRateTier.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.number("rateCardId", "Rate card (id)", true, null).fixed(),
                FieldSpec.decimal("lowerBound", "From", true, "Included: kg (WEIGHT, ZONE, FLAT), km (DISTANCE) or pallets (PALLET)"),
                FieldSpec.decimal("upperBound", "Up to", false, "Not included; empty = no limit"),
                FieldSpec.decimal("unitRate", "Unit rate", true, "Per kg / km / pallet, or the price itself for FLAT and ZONE"),
                FieldSpec.decimal("minimumCharge", "Minimum charge", true, "The least a shipment in this band costs"));
    }

    @Override
    public FreightRateTier create(String tenantId, Requests.RateTierRequest r) {
        FreightRateCard card = refs.rateCard(tenantId, r.rateCardId());
        FreightRateTier t = new FreightRateTier(tenantId);
        t.setRateCardId(card.getId());
        fill(t, r);
        return t;
    }

    @Override
    public void apply(FreightRateTier t, Requests.RateTierRequest r) {
        fill(t, r);
    }

    private void fill(FreightRateTier t, Requests.RateTierRequest r) {
        Rules.band(r.lowerBound(), r.upperBound(), "lowerBound", "upperBound");
        repository.findByTenantIdAndRateCardId(t.getTenantId(), t.getRateCardId()).stream()
                .filter(o -> !o.getId().equals(t.getId()) && (o.getLowerBound().compareTo(r.lowerBound()) == 0
                        || Rules.live(o) && Rules.bandsOverlap(o.getLowerBound(), o.getUpperBound(), r.lowerBound(), r.upperBound())))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("TIER_OVERLAP", "The card already has the band " + Rules.plain(o.getLowerBound()) + "-"
                            + (o.getUpperBound() == null ? "open" : Rules.plain(o.getUpperBound())) + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
                });
        t.setLowerBound(r.lowerBound());
        t.setUpperBound(r.upperBound());
        t.setUnitRate(r.unitRate());
        t.setMinimumCharge(r.minimumCharge());
    }

    @Override
    protected void describe(FreightRateTier t, Map<String, Object> v) {
        FreightRateCard card = refs.rateCardById(t.getRateCardId());
        v.put("rateCardId", t.getRateCardId());
        v.put("rateCode", card.getRateCode());
        v.put("rateBasis", card.getRateBasis().name());
        v.put("lowerBound", Rules.num(t.getLowerBound()));
        v.put("upperBound", Rules.num(t.getUpperBound()));
        v.put("unitRate", Rules.num(t.getUnitRate()));
        v.put("minimumCharge", Rules.num(t.getMinimumCharge()));
    }

    @Override
    public List<GovernedEntity> parents(FreightRateTier t) {
        return List.of(refs.rateCardById(t.getRateCardId()));
    }

    @Override
    public String summary(FreightRateTier t) {
        return refs.rateCardById(t.getRateCardId()).getRateCode() + " " + Rules.plain(t.getLowerBound()) + "-"
                + (t.getUpperBound() == null ? "open" : Rules.plain(t.getUpperBound()));
    }
}
