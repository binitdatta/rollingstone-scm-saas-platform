package com.rollingstone.scm.carrier.catalog.handlers;

import java.time.LocalDate;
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
import com.rollingstone.scm.carrier.model.FuelSurchargeSchedule;
import com.rollingstone.scm.carrier.model.FuelSurchargeTier;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * How a contract's fuel surcharge follows a published diesel price index (e.g. US-DOE-DIESEL in USD per gallon): its
 * tiers map index bands to a percentage of the line haul. One schedule per contract at a time.
 */
@Component
public class FuelScheduleHandler extends DetailHandler<FuelSurchargeSchedule, Requests.FuelScheduleRequest> {

    private final FuelSurchargeSchedule.Repository repository;
    private final FuelSurchargeTier.Repository tiers;
    private final CarrierRefs refs;

    public FuelScheduleHandler(Lookups lookups, FuelSurchargeSchedule.Repository repository, FuelSurchargeTier.Repository tiers, CarrierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.tiers = tiers;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.FUEL_SCHEDULE; }
    @Override public Class<Requests.FuelScheduleRequest> requestType() { return Requests.FuelScheduleRequest.class; }
    @Override public FuelSurchargeSchedule.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.text("contractNumber", "Contract", true, null).fixed(),
                FieldSpec.text("indexCode", "Price index", true, "e.g. US-DOE-DIESEL, UK-BEIS-DIESEL").fixed(),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, "Inside the contract"),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Empty = until the contract ends"));
    }

    @Override
    public FuelSurchargeSchedule create(String tenantId, Requests.FuelScheduleRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        CarrierContract contract = refs.contract(carrier, r.contractNumber());
        FuelSurchargeSchedule s = new FuelSurchargeSchedule(tenantId);
        s.setContractId(contract.getId());
        s.setIndexCode(r.indexCode().trim().toUpperCase(Locale.ROOT));
        fill(s, r, contract);
        return s;
    }

    @Override
    public void apply(FuelSurchargeSchedule s, Requests.FuelScheduleRequest r) {
        fill(s, r, refs.contractById(s.getContractId()));
    }

    private void fill(FuelSurchargeSchedule s, Requests.FuelScheduleRequest r, CarrierContract contract) {
        Rules.period(r.validFrom(), r.validTo());
        LocalDate to = r.validTo() == null ? contract.getValidTo() : r.validTo();
        if (!Rules.within(r.validFrom(), to, contract.getValidFrom(), contract.getValidTo())) {
            throw new ApiException.BusinessRule("RATE_OUTSIDE_CONTRACT", "Contract " + contract.getContractNumber() + " runs "
                    + contract.getValidFrom() + " to " + contract.getValidTo() + "; " + r.validFrom() + " to " + to + " is outside");
        }
        repository.findByTenantIdAndContractId(s.getTenantId(), s.getContractId()).stream()
                .filter(o -> !o.getId().equals(s.getId()) && (Rules.live(o) && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), to)
                        || o.getIndexCode().equals(s.getIndexCode()) && o.getValidFrom().equals(r.validFrom())))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("FUEL_SCHEDULE_OVERLAP", "Contract " + contract.getContractNumber() + " already has fuel schedule "
                            + o.getIndexCode() + " from " + o.getValidFrom() + " to " + o.getValidTo() + " (#" + o.getId() + ")");
                });
        s.setValidFrom(r.validFrom());
        s.setValidTo(to);
    }

    @Override
    public void readyToActivate(FuelSurchargeSchedule s) {
        if (tiers.findByTenantIdAndScheduleId(s.getTenantId(), s.getId()).stream().noneMatch(Rules::pendingOrActive)) {
            throw new ApiException.BusinessRule("FUEL_SCHEDULE_HAS_NO_TIERS", "Fuel schedule " + s.getIndexCode() + " has no tiers: add the"
                    + " index bands and their surcharge first");
        }
    }

    @Override
    public long activeDependents(FuelSurchargeSchedule s) {
        return tiers.findByTenantIdAndScheduleId(s.getTenantId(), s.getId()).stream().filter(GovernedEntity::isActive).count();
    }

    @Override
    protected void describe(FuelSurchargeSchedule s, Map<String, Object> v) {
        CarrierContract contract = refs.contractById(s.getContractId());
        v.put("carrierCode", refs.carrierCode(contract.getCarrierId()));
        v.put("contractNumber", contract.getContractNumber());
        v.put("indexCode", s.getIndexCode());
        v.put("validFrom", s.getValidFrom());
        v.put("validTo", s.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(FuelSurchargeSchedule s) {
        return List.of(refs.contractById(s.getContractId()));
    }

    @Override
    public String summary(FuelSurchargeSchedule s) {
        return refs.contractNumber(s.getContractId()) + " fuel " + s.getIndexCode();
    }
}
