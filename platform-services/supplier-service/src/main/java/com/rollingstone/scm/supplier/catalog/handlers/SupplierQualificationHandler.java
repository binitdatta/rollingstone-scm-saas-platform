package com.rollingstone.scm.supplier.catalog.handlers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.supplier.catalog.CodedHandler;
import com.rollingstone.scm.supplier.catalog.DetailHandler;
import com.rollingstone.scm.supplier.catalog.FieldSpec;
import com.rollingstone.scm.supplier.catalog.Lookups;
import com.rollingstone.scm.supplier.catalog.MasterType;
import com.rollingstone.scm.supplier.catalog.Requests;
import com.rollingstone.scm.supplier.common.error.ApiException;
import com.rollingstone.scm.supplier.model.*;
import com.rollingstone.scm.supplier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.supplier.remote.OwnerServices;
import com.rollingstone.scm.supplier.remote.OwnerServices.Ref;

/**
 * A request to qualify a supplier. The decision IS the four-eyes step: an approver other than the submitter approves
 * (the supplier becomes QUALIFIED) or rejects with a rationale (REJECTED). A decided request is final; to qualify
 * again, submit a new one. Before approval the supplier needs at least one ACTIVE certification that has not expired,
 * and its latest ACTIVE risk assessment must not be CRITICAL. Qualification may run while the supplier record itself
 * is still a DRAFT (due diligence and master data are checked in parallel), so it has no parent.
 */
@Component
public class SupplierQualificationHandler extends DetailHandler<SupplierQualification, Requests.SupplierQualificationRequest> {

    private final SupplierQualification.Repository repository;
    private final SupplierRefs refs;
    private final SupplierCertification.Repository certifications;
    private final SupplierRiskAssessment.Repository risks;
    private final QualificationStatus status;
    private final java.time.Clock clock;

    public SupplierQualificationHandler(Lookups lookups, SupplierQualification.Repository repository, SupplierRefs refs,
                                        SupplierCertification.Repository certifications, SupplierRiskAssessment.Repository risks,
                                        QualificationStatus status, java.time.Clock clock) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.certifications = certifications;
        this.risks = risks;
        this.status = status;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_QUALIFICATION; }
    @Override public Class<Requests.SupplierQualificationRequest> requestType() { return Requests.SupplierQualificationRequest.class; }
    @Override public SupplierQualification.Repository repository() { return repository; }
    @Override public boolean updatable() { return false; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, "Approve = qualified, reject (with rationale) = rejected").fixed());
    }

    @Override
    public SupplierQualification create(String tenantId, Requests.SupplierQualificationRequest r) {
        Supplier s = refs.supplier(tenantId, r.supplierCode());
        repository.findByTenantIdAndSupplierId(tenantId, s.getId()).stream()
                .filter(q -> q.getLifecycleStatus() == Lifecycle.DRAFT && q.getDecision() == SupplierQualification.Decision.PENDING)
                .findFirst().ifPresent(q -> {
                    throw new ApiException.Conflict("QUALIFICATION_PENDING", "Supplier " + s.getCode() + " already has a pending qualification (#"
                            + q.getId() + "); decide that one first");
                });
        SupplierQualification q = new SupplierQualification(tenantId);
        q.update(s.getId(), clock.instant());
        q.decide(SupplierQualification.Decision.PENDING, null, null, null);
        return q;
    }

    @Override
    public void apply(SupplierQualification q, Requests.SupplierQualificationRequest r) {
        throw new ApiException.BusinessRule("NOT_UPDATABLE", "A qualification request has nothing to edit: approve it, reject it with a rationale, or archive it");
    }

    @Override
    public void readyToActivate(SupplierQualification q) {
        if (q.getDecision() != SupplierQualification.Decision.PENDING) {
            throw new ApiException.BusinessRule("QUALIFICATION_DECIDED", "This qualification was already " + q.getDecision()
                    + "; submit a new one to qualify the supplier again");
        }
        LocalDate today = LocalDate.now(clock);
        List<String> missing = new ArrayList<>();
        boolean certified = certifications.findByTenantIdAndSupplierId(q.getTenantId(), q.getSupplierId()).stream()
                .anyMatch(c -> c.isActive() && (c.getExpiresOn() == null || c.getExpiresOn().isAfter(today)));
        if (!certified) {
            missing.add("an ACTIVE certification that has not expired");
        }
        risks.findByTenantIdAndSupplierId(q.getTenantId(), q.getSupplierId()).stream().filter(GovernedEntity::isActive)
                .max(java.util.Comparator.comparing(SupplierRiskAssessment::getAssessedAt))
                .filter(r -> r.getRiskLevel() == SupplierRiskAssessment.RiskLevel.CRITICAL)
                .ifPresent(r -> missing.add("a risk assessment below CRITICAL (the latest, of " + r.getAssessedAt() + ", is CRITICAL)"));
        if (!missing.isEmpty()) {
            throw new ApiException.BusinessRule("QUALIFICATION_INCOMPLETE", "Supplier " + refs.supplierCode(q.getSupplierId())
                    + " cannot be qualified yet: it needs " + String.join(" and ", missing));
        }
    }

    @Override
    public void onActivated(SupplierQualification q, String who, Instant now, String comment, boolean reactivation) {
        q.decide(SupplierQualification.Decision.APPROVED, who, now, comment);
        status.change(refs.supplierById(q.getSupplierId()), Supplier.Qualification.QUALIFIED, who, now,
                "Qualification #" + q.getId() + " approved" + (comment == null ? "" : ": " + comment));
    }

    @Override
    public void onRejected(SupplierQualification q, String who, Instant now, String comment) {
        if (q.getDecision() != SupplierQualification.Decision.PENDING) {
            throw new ApiException.BusinessRule("QUALIFICATION_DECIDED", "This qualification was already " + q.getDecision());
        }
        q.decide(SupplierQualification.Decision.REJECTED, who, now, comment);
        Supplier s = refs.supplierById(q.getSupplierId());
        if (s.getQualificationStatus() != Supplier.Qualification.QUALIFIED) {   // a failed re-qualification does not disqualify on its own
            status.change(s, Supplier.Qualification.REJECTED, who, now, "Qualification #" + q.getId() + " rejected: " + comment);
        }
    }

    @Override
    protected void describe(SupplierQualification q, Map<String, Object> v) {
        v.put("supplierCode", refs.supplierCode(q.getSupplierId()));
        v.put("submittedAt", q.getSubmittedAt());
        v.put("decision", q.getDecision().name());
        v.put("reviewedBy", q.getReviewedBy());
        v.put("reviewedAt", q.getReviewedAt());
        v.put("rationale", q.getRationale());
    }

    @Override
    public String summary(SupplierQualification q) {
        return refs.supplierCode(q.getSupplierId()) + " qualification #" + q.getId() + " " + q.getDecision();
    }
}
