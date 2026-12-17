package com.rollingstone.scm.carrier.catalog.handlers;

import java.time.Clock;
import java.time.Instant;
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
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierInsurance;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.remote.OwnerServices;
import com.rollingstone.scm.carrier.remote.OwnerServices.Ref;

/**
 * An insurance policy of a carrier, with the certificate as an object key. CARGO and AUTO_LIABILITY in force are needed
 * to qualify the carrier; US auto liability must be at least USD 750,000 (the FMCSA minimum for general freight).
 * Approving or deactivating a policy recomputes the carrier's qualification.
 */
@Component
public class InsuranceHandler extends DetailHandler<CarrierInsurance, Requests.InsuranceRequest> {

    private final CarrierInsurance.Repository repository;
    private final CarrierRefs refs;
    private final OwnerServices owners;
    private final CarrierQualification qualification;
    private final Clock clock;

    public InsuranceHandler(Lookups lookups, CarrierInsurance.Repository repository, CarrierRefs refs, OwnerServices owners,
                            CarrierQualification qualification, Clock clock) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.owners = owners;
        this.qualification = qualification;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.INSURANCE; }
    @Override public Class<Requests.InsuranceRequest> requestType() { return Requests.InsuranceRequest.class; }
    @Override public CarrierInsurance.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.text("policyNumber", "Policy number", true, null).fixed(),
                FieldSpec.options("coverageType", "Coverage", Rules.COVERAGE_TYPES, "CARGO and AUTO_LIABILITY are needed to qualify").fixed(),
                FieldSpec.decimal("coverageAmount", "Coverage amount", true, "US auto liability: at least 750000 USD").locked(),
                FieldSpec.text("currencyCode", "Currency", true, "ISO 4217").locked(),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null).locked(),
                FieldSpec.of("validTo", "Valid to", "DATE", true, "Renewals are a new policy record"),
                FieldSpec.text("documentRef", "Certificate (object key)", true, "e.g. carriers/glf/coi-cargo-2026.pdf"));
    }

    @Override
    public CarrierInsurance create(String tenantId, Requests.InsuranceRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        String number = r.policyNumber().trim();
        String coverage = Rules.oneOf(r.coverageType(), Rules.COVERAGE_TYPES, "coverageType");
        repository.findByTenantIdAndCarrierId(tenantId, carrier.getId()).stream()
                .filter(o -> o.getPolicyNumber().equals(number) && o.getCoverageType().equals(coverage)).findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("POLICY_EXISTS", carrier.getCarrierCode() + " already has " + coverage + " policy " + number
                            + " (#" + o.getId() + ", " + o.getLifecycleStatus() + "); a renewal has a new policy number");
                });
        CarrierInsurance i = new CarrierInsurance(tenantId);
        i.setCarrierId(carrier.getId());
        i.setPolicyNumber(number);
        i.setCoverageType(coverage);
        fill(i, r);
        return i;
    }

    @Override
    public void apply(CarrierInsurance i, Requests.InsuranceRequest r) {
        fill(i, r);
    }

    private void fill(CarrierInsurance i, Requests.InsuranceRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        if (!r.currencyCode().equals(i.getCurrencyCode())) {
            owners.requireActive(i.getTenantId(), List.of(Ref.currency(r.currencyCode(), "currencyCode")));
        }
        if ("AUTO_LIABILITY".equals(i.getCoverageType()) && "USD".equals(r.currencyCode())
                && r.coverageAmount().compareTo(Rules.US_AUTO_LIABILITY_MINIMUM) < 0) {
            throw new ApiException.BusinessRule("BELOW_MINIMUM_COVERAGE", "US auto liability must be at least USD "
                    + Rules.plain(Rules.US_AUTO_LIABILITY_MINIMUM) + "; " + Rules.plain(r.coverageAmount()) + " is below");
        }
        i.setCoverageAmount(r.coverageAmount());
        i.setCurrencyCode(r.currencyCode());
        i.setValidFrom(r.validFrom());
        i.setValidTo(r.validTo());
        i.setDocumentRef(Rules.objectKey(r.documentRef(), "documentRef"));
    }

    @Override
    public void readyToActivate(CarrierInsurance i) {
        if (i.getValidTo().isBefore(LocalDate.now(clock))) {
            throw new ApiException.BusinessRule("INSURANCE_EXPIRED", "Policy " + i.getPolicyNumber() + " ended on " + i.getValidTo());
        }
    }

    @Override
    public void onActivated(CarrierInsurance i, String who, Instant now, String comment, boolean reactivation) {
        qualification.refresh(refs.carrierById(i.getCarrierId()), who, now, i.getCoverageType() + " policy " + i.getPolicyNumber() + " approved");
    }

    @Override
    public void onDeactivated(CarrierInsurance i, String who, Instant now) {
        qualification.refresh(refs.carrierById(i.getCarrierId()), who, now, i.getCoverageType() + " policy " + i.getPolicyNumber() + " deactivated");
    }

    @Override
    protected void describe(CarrierInsurance i, Map<String, Object> v) {
        v.put("carrierCode", refs.carrierCode(i.getCarrierId()));
        v.put("policyNumber", i.getPolicyNumber());
        v.put("coverageType", i.getCoverageType());
        v.put("coverageAmount", Rules.num(i.getCoverageAmount()));
        v.put("currencyCode", i.getCurrencyCode());
        v.put("validFrom", i.getValidFrom());
        v.put("validTo", i.getValidTo());
        v.put("documentRef", i.getDocumentRef());
        v.put("inForce", i.isActive() && Rules.covers(i.getValidFrom(), i.getValidTo(), LocalDate.now(clock)));
    }

    @Override
    public List<GovernedEntity> parents(CarrierInsurance i) {
        return List.of(refs.carrierById(i.getCarrierId()));
    }

    @Override
    public String summary(CarrierInsurance i) {
        return refs.carrierCode(i.getCarrierId()) + " " + i.getCoverageType() + " " + i.getPolicyNumber() + " to " + i.getValidTo();
    }
}
