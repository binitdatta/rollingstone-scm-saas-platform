package com.rollingstone.scm.carrier.catalog.handlers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.DetailHandler;
import com.rollingstone.scm.carrier.catalog.FieldSpec;
import com.rollingstone.scm.carrier.catalog.Lookups;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.Requests;
import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.AccessorialType;
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierAccessorialRate;
import com.rollingstone.scm.carrier.model.CarrierAccessorialRate.RateBasis;
import com.rollingstone.scm.carrier.model.CarrierContract;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * What a contract charges for an accessorial: FLAT per shipment, PERCENT of the line haul (at most 100), or PER_UNIT
 * (per hour of detention, per pallet ...). One rate per accessorial and contract at a time, inside the contract.
 */
@Component
public class AccessorialRateHandler extends DetailHandler<CarrierAccessorialRate, Requests.AccessorialRateRequest> {

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final CarrierAccessorialRate.Repository repository;
    private final CarrierRefs refs;

    public AccessorialRateHandler(Lookups lookups, CarrierAccessorialRate.Repository repository, CarrierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.ACCESSORIAL_RATE; }
    @Override public Class<Requests.AccessorialRateRequest> requestType() { return Requests.AccessorialRateRequest.class; }
    @Override public CarrierAccessorialRate.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.text("contractNumber", "Contract", true, null).fixed(),
                FieldSpec.ref("accessorialCode", "Accessorial", MasterType.ACCESSORIAL_TYPE, null).fixed(),
                FieldSpec.options("rateBasis", "Basis", List.of("FLAT", "PERCENT", "PER_UNIT"), "PERCENT is of the line haul").fixed(),
                FieldSpec.decimal("rateValue", "Rate", true, "Amount in the contract's currency, or a percentage"),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, "Inside the contract"),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Empty = until the contract ends"));
    }

    @Override
    public CarrierAccessorialRate create(String tenantId, Requests.AccessorialRateRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        CarrierContract contract = refs.contract(carrier, r.contractNumber());
        AccessorialType accessorial = refs.accessorial(tenantId, r.accessorialCode());
        CarrierAccessorialRate a = new CarrierAccessorialRate(tenantId);
        a.setContractId(contract.getId());
        a.setAccessorialId(accessorial.getId());
        a.setRateBasis(Rules.oneOf(r.rateBasis(), RateBasis.class, "rateBasis"));
        fill(a, r, contract);
        return a;
    }

    @Override
    public void apply(CarrierAccessorialRate a, Requests.AccessorialRateRequest r) {
        fill(a, r, refs.contractById(a.getContractId()));
    }

    private void fill(CarrierAccessorialRate a, Requests.AccessorialRateRequest r, CarrierContract contract) {
        Rules.period(r.validFrom(), r.validTo());
        if (a.getRateBasis() == RateBasis.PERCENT && r.rateValue().compareTo(HUNDRED) > 0) {
            throw new ApiException.BusinessRule("PERCENT_TOO_HIGH", "A PERCENT accessorial is at most 100 (% of the line haul), not "
                    + Rules.plain(r.rateValue()));
        }
        LocalDate to = r.validTo() == null ? contract.getValidTo() : r.validTo();
        if (!Rules.within(r.validFrom(), to, contract.getValidFrom(), contract.getValidTo())) {
            throw new ApiException.BusinessRule("RATE_OUTSIDE_CONTRACT", "Contract " + contract.getContractNumber() + " runs "
                    + contract.getValidFrom() + " to " + contract.getValidTo() + "; " + r.validFrom() + " to " + to + " is outside");
        }
        repository.findByTenantIdAndContractId(a.getTenantId(), a.getContractId()).stream()
                .filter(o -> !o.getId().equals(a.getId()) && o.getAccessorialId().equals(a.getAccessorialId())
                        && (o.getValidFrom().equals(r.validFrom()) || Rules.live(o) && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), to)))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("ACCESSORIAL_RATE_OVERLAP", "Contract " + contract.getContractNumber() + " already prices "
                            + refs.accessorialCode(a.getAccessorialId()) + " from " + o.getValidFrom() + " to " + o.getValidTo() + " (#" + o.getId() + ")");
                });
        a.setRateValue(r.rateValue());
        a.setValidFrom(r.validFrom());
        a.setValidTo(to);
    }

    @Override
    protected void describe(CarrierAccessorialRate a, Map<String, Object> v) {
        CarrierContract contract = refs.contractById(a.getContractId());
        v.put("carrierCode", refs.carrierCode(contract.getCarrierId()));
        v.put("contractNumber", contract.getContractNumber());
        v.put("accessorialCode", refs.accessorialCode(a.getAccessorialId()));
        v.put("rateBasis", a.getRateBasis().name());
        v.put("rateValue", Rules.num(a.getRateValue()));
        v.put("currencyCode", contract.getCurrencyCode());
        v.put("validFrom", a.getValidFrom());
        v.put("validTo", a.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(CarrierAccessorialRate a) {
        return List.of(refs.contractById(a.getContractId()), refs.accessorialById(a.getAccessorialId()));
    }

    @Override
    public String summary(CarrierAccessorialRate a) {
        return refs.contractNumber(a.getContractId()) + " " + refs.accessorialCode(a.getAccessorialId()) + " " + a.getRateBasis() + " "
                + Rules.plain(a.getRateValue());
    }
}
