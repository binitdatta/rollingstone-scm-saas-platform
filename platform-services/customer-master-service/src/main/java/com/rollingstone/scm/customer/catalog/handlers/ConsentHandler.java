package com.rollingstone.scm.customer.catalog.handlers;

import java.time.Clock;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerConsent;
import com.rollingstone.scm.customer.model.CustomerConsent.Decision;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;

/**
 * A consent decision the customer made for one purpose (marketing e-mail, profiling...), under a version of the
 * privacy policy. It is the customer's own act, recorded as it happened: ACTIVE at once (no second approver), never
 * edited. A change of mind is a new record; the latest one for a purpose is the one that counts. GRANTED needs
 * evidence (the form submission, the double opt-in confirmation id).
 */
@Component
public class ConsentHandler extends DetailHandler<CustomerConsent, Requests.ConsentRequest> {

    private final CustomerConsent.Repository repository;
    private final CustomerRefs refs;
    private final Clock clock;

    public ConsentHandler(Lookups lookups, CustomerConsent.Repository repository, CustomerRefs refs, Clock clock) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.CONSENT; }
    @Override public Class<Requests.ConsentRequest> requestType() { return Requests.ConsentRequest.class; }
    @Override public CustomerConsent.Repository repository() { return repository; }

    @Override
    public Lifecycle initialStatus() {
        return Lifecycle.ACTIVE;
    }

    @Override
    public boolean updatable() {
        return false;
    }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("customerCode", "Customer", MasterType.CUSTOMER, null).fixed(),
                FieldSpec.options("purposeCode", "Purpose", Rules.CONSENT_PURPOSES, null).fixed(),
                FieldSpec.options("decision", "Decision", List.of("GRANTED", "WITHDRAWN"), null).fixed(),
                FieldSpec.text("policyVersion", "Privacy policy version", true, "e.g. 2026-09").fixed(),
                FieldSpec.text("evidenceRef", "Evidence", false, "Required for GRANTED: form submission or opt-in confirmation id").fixed());
    }

    @Override
    public CustomerConsent create(String tenantId, Requests.ConsentRequest r) {
        Customer c = refs.customer(tenantId, r.customerCode());
        String purpose = Rules.oneOf(r.purposeCode(), Rules.CONSENT_PURPOSES, "purposeCode");
        Decision decision = Rules.oneOf(r.decision(), Decision.class, "decision");
        String evidence = blankToNull(r.evidenceRef());
        if (decision == Decision.GRANTED && evidence == null) {
            throw new ApiException.BusinessRule("EVIDENCE_REQUIRED", "A GRANTED consent needs its evidence (evidenceRef): without proof"
                    + " of how the customer agreed, the consent does not count");
        }
        CustomerConsent consent = new CustomerConsent(tenantId);
        consent.setCustomerId(c.getId());
        consent.setPurposeCode(purpose);
        consent.setDecision(decision);
        consent.setPolicyVersion(r.policyVersion().trim());
        consent.setEvidenceRef(evidence);
        consent.setRecordedAt(clock.instant());
        return consent;
    }

    @Override
    public void apply(CustomerConsent consent, Requests.ConsentRequest r) {
        throw new ApiException.BusinessRule("CONSENT_NOT_UPDATABLE", "A consent is recorded as the customer gave it and never edited;"
                + " record a new decision for the purpose instead (the latest one counts)");
    }

    @Override
    protected void describe(CustomerConsent consent, Map<String, Object> v) {
        v.put("customerCode", refs.customerCode(consent.getCustomerId()));
        v.put("purposeCode", consent.getPurposeCode());
        v.put("decision", consent.getDecision().name());
        v.put("recordedAt", consent.getRecordedAt());
        v.put("policyVersion", consent.getPolicyVersion());
        v.put("evidenceRef", consent.getEvidenceRef());
    }

    /** None: a consent given at sign-up counts while the customer is still a DRAFT (an archived customer is refused above). */
    @Override
    public List<GovernedEntity> parents(CustomerConsent consent) {
        return List.of();
    }

    @Override
    public String summary(CustomerConsent consent) {
        return refs.customerCode(consent.getCustomerId()) + " " + consent.getPurposeCode() + " " + consent.getDecision();
    }
}
