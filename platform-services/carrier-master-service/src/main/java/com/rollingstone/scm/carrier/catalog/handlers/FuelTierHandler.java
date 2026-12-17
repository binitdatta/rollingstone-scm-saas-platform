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
import com.rollingstone.scm.carrier.model.FuelSurchargeSchedule;
import com.rollingstone.scm.carrier.model.FuelSurchargeTier;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/** An index band of a fuel schedule [indexLower, indexUpper) and the surcharge it adds, in % of the line haul. */
@Component
public class FuelTierHandler extends DetailHandler<FuelSurchargeTier, Requests.FuelTierRequest> {

    private final FuelSurchargeTier.Repository repository;
    private final CarrierRefs refs;

    public FuelTierHandler(Lookups lookups, FuelSurchargeTier.Repository repository, CarrierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.FUEL_TIER; }
    @Override public Class<Requests.FuelTierRequest> requestType() { return Requests.FuelTierRequest.class; }
    @Override public FuelSurchargeTier.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.number("scheduleId", "Fuel schedule (id)", true, null).fixed(),
                FieldSpec.decimal("indexLower", "Index from", true, "Included, e.g. 3.50 (USD per gallon)"),
                FieldSpec.decimal("indexUpper", "Index up to", false, "Not included; empty = no limit"),
                FieldSpec.decimal("surchargePercent", "Surcharge %", true, "0-100, of the line haul"));
    }

    @Override
    public FuelSurchargeTier create(String tenantId, Requests.FuelTierRequest r) {
        FuelSurchargeSchedule schedule = refs.schedule(tenantId, r.scheduleId());
        FuelSurchargeTier t = new FuelSurchargeTier(tenantId);
        t.setScheduleId(schedule.getId());
        fill(t, r);
        return t;
    }

    @Override
    public void apply(FuelSurchargeTier t, Requests.FuelTierRequest r) {
        fill(t, r);
    }

    private void fill(FuelSurchargeTier t, Requests.FuelTierRequest r) {
        Rules.band(r.indexLower(), r.indexUpper(), "indexLower", "indexUpper");
        repository.findByTenantIdAndScheduleId(t.getTenantId(), t.getScheduleId()).stream()
                .filter(o -> !o.getId().equals(t.getId()) && (o.getIndexLower().compareTo(r.indexLower()) == 0
                        || Rules.live(o) && Rules.bandsOverlap(o.getIndexLower(), o.getIndexUpper(), r.indexLower(), r.indexUpper())))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("TIER_OVERLAP", "The schedule already has the band " + Rules.plain(o.getIndexLower()) + "-"
                            + (o.getIndexUpper() == null ? "open" : Rules.plain(o.getIndexUpper())) + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
                });
        t.setIndexLower(r.indexLower());
        t.setIndexUpper(r.indexUpper());
        t.setSurchargePercent(r.surchargePercent());
    }

    @Override
    protected void describe(FuelSurchargeTier t, Map<String, Object> v) {
        v.put("scheduleId", t.getScheduleId());
        v.put("indexCode", refs.scheduleById(t.getScheduleId()).getIndexCode());
        v.put("indexLower", Rules.num(t.getIndexLower()));
        v.put("indexUpper", Rules.num(t.getIndexUpper()));
        v.put("surchargePercent", Rules.num(t.getSurchargePercent()));
    }

    @Override
    public List<GovernedEntity> parents(FuelSurchargeTier t) {
        return List.of(refs.scheduleById(t.getScheduleId()));
    }

    @Override
    public String summary(FuelSurchargeTier t) {
        return refs.scheduleById(t.getScheduleId()).getIndexCode() + " " + Rules.plain(t.getIndexLower()) + "-"
                + (t.getIndexUpper() == null ? "open" : Rules.plain(t.getIndexUpper())) + ": " + Rules.plain(t.getSurchargePercent()) + "%";
    }
}
