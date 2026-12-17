package com.rollingstone.scm.carrier.catalog.handlers;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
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
import com.rollingstone.scm.carrier.model.CarrierAccessorialRate;
import com.rollingstone.scm.carrier.model.CarrierContract;
import com.rollingstone.scm.carrier.model.CarrierContract.ContractStatus;
import com.rollingstone.scm.carrier.model.FreightRateCard;
import com.rollingstone.scm.carrier.model.FuelSurchargeSchedule;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.remote.OwnerServices;
import com.rollingstone.scm.carrier.remote.OwnerServices.Ref;

/**
 * A freight agreement with a carrier for a period in one currency; its rate cards, accessorial rates and fuel schedules
 * lie inside it. It is approved only for a qualified (APPROVED) carrier and not after it ended; two ACTIVE contracts of
 * a carrier in the same currency may not overlap. The contract status follows the record: DRAFT, APPROVED (approved),
 * TERMINATED (deactivated).
 */
@Component
public class CarrierContractHandler extends DetailHandler<CarrierContract, Requests.CarrierContractRequest> {

    private final CarrierContract.Repository repository;
    private final FreightRateCard.Repository rateCards;
    private final CarrierAccessorialRate.Repository accessorialRates;
    private final FuelSurchargeSchedule.Repository fuelSchedules;
    private final CarrierRefs refs;
    private final OwnerServices owners;
    private final Clock clock;

    public CarrierContractHandler(Lookups lookups, CarrierContract.Repository repository, FreightRateCard.Repository rateCards,
                                  CarrierAccessorialRate.Repository accessorialRates, FuelSurchargeSchedule.Repository fuelSchedules,
                                  CarrierRefs refs, OwnerServices owners, Clock clock) {
        super(lookups);
        this.repository = repository;
        this.rateCards = rateCards;
        this.accessorialRates = accessorialRates;
        this.fuelSchedules = fuelSchedules;
        this.refs = refs;
        this.owners = owners;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.CARRIER_CONTRACT; }
    @Override public Class<Requests.CarrierContractRequest> requestType() { return Requests.CarrierContractRequest.class; }
    @Override public CarrierContract.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.text("contractNumber", "Contract number", true, "e.g. GLF-2026").fixed(),
                FieldSpec.text("currencyCode", "Currency", true, "ISO 4217; every rate of the contract is in it").locked(),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null).locked(),
                FieldSpec.of("validTo", "Valid to", "DATE", true, "Last day; its rates must end by then"),
                FieldSpec.text("documentRef", "Signed contract (object key)", false, "e.g. carriers/glf/contract-2026.pdf"));
    }

    @Override
    public CarrierContract create(String tenantId, Requests.CarrierContractRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        String number = r.contractNumber().trim();
        repository.findByTenantIdAndCarrierIdAndContractNumber(tenantId, carrier.getId(), number).ifPresent(o -> {
            throw new ApiException.Conflict("CONTRACT_NUMBER_EXISTS", carrier.getCarrierCode() + " already has contract " + number + " (#" + o.getId() + ")");
        });
        CarrierContract c = new CarrierContract(tenantId);
        c.setCarrierId(carrier.getId());
        c.setContractNumber(number);
        c.setContractStatus(ContractStatus.DRAFT);
        fill(c, r);
        return c;
    }

    @Override
    public void apply(CarrierContract c, Requests.CarrierContractRequest r) {
        fill(c, r);
        List<String> outside = new ArrayList<>();
        rateCards.findByTenantIdAndContractId(c.getTenantId(), c.getId()).stream()
                .filter(x -> Rules.live(x) && !Rules.within(x.getValidFrom(), x.getValidTo(), r.validFrom(), r.validTo()))
                .forEach(x -> outside.add("rate card " + x.getRateCode()));
        accessorialRates.findByTenantIdAndContractId(c.getTenantId(), c.getId()).stream()
                .filter(x -> Rules.live(x) && !Rules.within(x.getValidFrom(), x.getValidTo(), r.validFrom(), r.validTo()))
                .forEach(x -> outside.add("accessorial " + refs.accessorialCode(x.getAccessorialId())));
        fuelSchedules.findByTenantIdAndContractId(c.getTenantId(), c.getId()).stream()
                .filter(x -> Rules.live(x) && !Rules.within(x.getValidFrom(), x.getValidTo(), r.validFrom(), r.validTo()))
                .forEach(x -> outside.add("fuel schedule " + x.getIndexCode()));
        if (!outside.isEmpty()) {
            throw new ApiException.BusinessRule("RATES_OUTSIDE_CONTRACT", "These would run outside " + r.validFrom() + " to " + r.validTo()
                    + ": " + String.join(", ", outside) + ". Shorten them first");
        }
    }

    private void fill(CarrierContract c, Requests.CarrierContractRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        if (!r.currencyCode().equals(c.getCurrencyCode())) {
            owners.requireActive(c.getTenantId(), List.of(Ref.currency(r.currencyCode(), "currencyCode")));
        }
        c.setCurrencyCode(r.currencyCode());
        c.setValidFrom(r.validFrom());
        c.setValidTo(r.validTo());
        c.setDocumentRef(Rules.objectKey(r.documentRef(), "documentRef"));
    }

    @Override
    public void readyToActivate(CarrierContract c) {
        Carrier carrier = refs.carrierById(c.getCarrierId());
        if (carrier.getQualificationStatus() != Carrier.QualificationStatus.APPROVED) {
            throw new ApiException.BusinessRule("CARRIER_NOT_QUALIFIED", carrier.getCarrierCode() + " is " + carrier.getQualificationStatus()
                    + ": contracts are approved only with qualified carriers (insured and authorized)");
        }
        if (c.getValidTo().isBefore(LocalDate.now(clock))) {
            throw new ApiException.BusinessRule("CONTRACT_EXPIRED", "Contract " + c.getContractNumber() + " ended on " + c.getValidTo());
        }
        repository.findByTenantIdAndCarrierId(c.getTenantId(), c.getCarrierId()).stream()
                .filter(o -> !o.getId().equals(c.getId()) && o.isActive() && o.getCurrencyCode().equals(c.getCurrencyCode())
                        && Rules.overlaps(o.getValidFrom(), o.getValidTo(), c.getValidFrom(), c.getValidTo()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("CONTRACT_OVERLAP", carrier.getCarrierCode() + " already has ACTIVE contract "
                            + o.getContractNumber() + " in " + o.getCurrencyCode() + " from " + o.getValidFrom() + " to " + o.getValidTo());
                });
    }

    @Override
    public void onActivated(CarrierContract c, String who, Instant now, String comment, boolean reactivation) {
        c.setContractStatus(ContractStatus.APPROVED);
    }

    @Override
    public void onDeactivated(CarrierContract c, String who, Instant now) {
        c.setContractStatus(ContractStatus.TERMINATED);
    }

    @Override
    public long activeDependents(CarrierContract c) {
        return rateCards.findByTenantIdAndContractId(c.getTenantId(), c.getId()).stream().filter(GovernedEntity::isActive).count()
                + accessorialRates.findByTenantIdAndContractId(c.getTenantId(), c.getId()).stream().filter(GovernedEntity::isActive).count()
                + fuelSchedules.findByTenantIdAndContractId(c.getTenantId(), c.getId()).stream().filter(GovernedEntity::isActive).count();
    }

    @Override
    protected void describe(CarrierContract c, Map<String, Object> v) {
        v.put("carrierCode", refs.carrierCode(c.getCarrierId()));
        v.put("contractNumber", c.getContractNumber());
        v.put("currencyCode", c.getCurrencyCode());
        v.put("validFrom", c.getValidFrom());
        v.put("validTo", c.getValidTo());
        v.put("documentRef", c.getDocumentRef());
        v.put("contractStatus", c.getContractStatus().name());
        v.put("inForce", c.isActive() && Rules.covers(c.getValidFrom(), c.getValidTo(), LocalDate.now(clock)));
    }

    @Override
    public List<GovernedEntity> parents(CarrierContract c) {
        return List.of(refs.carrierById(c.getCarrierId()));
    }

    @Override
    public String summary(CarrierContract c) {
        return refs.carrierCode(c.getCarrierId()) + " " + c.getContractNumber() + " (" + c.getCurrencyCode() + ")";
    }
}
