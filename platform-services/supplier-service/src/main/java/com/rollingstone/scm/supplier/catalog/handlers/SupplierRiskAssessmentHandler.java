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
 * A risk assessment of a supplier: level, optional score (0-100, which must fall in the level's band), findings, and
 * who assessed it (the caller, recorded by the service). Approving a CRITICAL assessment suspends a QUALIFIED
 * supplier on the spot: no new contracts or sourcing until it is qualified again.
 */
@Component
public class SupplierRiskAssessmentHandler extends DetailHandler<SupplierRiskAssessment, Requests.SupplierRiskAssessmentRequest> {

    private final SupplierRiskAssessment.Repository repository;
    private final SupplierRefs refs;
    private final QualificationStatus status;
    private final com.rollingstone.scm.supplier.common.security.CurrentActor currentActor;
    private final java.time.Clock clock;

    public SupplierRiskAssessmentHandler(Lookups lookups, SupplierRiskAssessment.Repository repository, SupplierRefs refs, QualificationStatus status,
                                         com.rollingstone.scm.supplier.common.security.CurrentActor currentActor, java.time.Clock clock) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.status = status;
        this.currentActor = currentActor;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_RISK_ASSESSMENT; }
    @Override public Class<Requests.SupplierRiskAssessmentRequest> requestType() { return Requests.SupplierRiskAssessmentRequest.class; }
    @Override public SupplierRiskAssessment.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.of("assessedAt", "Assessed at", "DATETIME", false, "ISO instant, e.g. 2026-12-01T09:00:00Z; empty = now").locked(),
                FieldSpec.options("riskLevel", "Risk level", List.of("LOW", "MEDIUM", "HIGH", "CRITICAL"), "CRITICAL suspends a qualified supplier when approved").locked(),
                FieldSpec.decimal("score", "Score (0-100)", false, "LOW < 25 <= MEDIUM < 50 <= HIGH < 75 <= CRITICAL").locked(),
                FieldSpec.text("findings", "Findings", false, null));
    }

    @Override
    public SupplierRiskAssessment create(String tenantId, Requests.SupplierRiskAssessmentRequest r) {
        SupplierRiskAssessment a = new SupplierRiskAssessment(tenantId);
        a.assessor(currentActor.get().auditName());
        fill(a, r);
        return a;
    }

    @Override
    public void apply(SupplierRiskAssessment a, Requests.SupplierRiskAssessmentRequest r) {
        fill(a, r);
    }

    private void fill(SupplierRiskAssessment a, Requests.SupplierRiskAssessmentRequest r) {
        Supplier s = refs.supplier(a.getTenantId(), r.supplierCode());
        Instant now = clock.instant();
        Instant at = r.assessedAt() != null ? r.assessedAt() : a.getAssessedAt() != null ? a.getAssessedAt() : now;
        if (at.isAfter(now.plusSeconds(300))) {
            throw new ApiException.BusinessRule("ASSESSED_IN_FUTURE", "assessedAt " + at + " is in the future");
        }
        SupplierRiskAssessment.RiskLevel level = SupplierRiskAssessment.RiskLevel.valueOf(r.riskLevel());
        if (r.score() != null && Rules.levelFor(r.score()) != level) {
            throw new ApiException.BusinessRule("SCORE_LEVEL_MISMATCH", "A score of " + Rules.plain(r.score()) + " is " + Rules.levelFor(r.score())
                    + ", not " + level + " (LOW < 25 <= MEDIUM < 50 <= HIGH < 75 <= CRITICAL)");
        }
        a.update(s.getId(), at, level, r.score(), blankToNull(r.findings()));
    }

    @Override
    public void onActivated(SupplierRiskAssessment a, String who, Instant now, String comment, boolean reactivation) {
        Supplier s = refs.supplierById(a.getSupplierId());
        if (a.getRiskLevel() == SupplierRiskAssessment.RiskLevel.CRITICAL && s.getQualificationStatus() == Supplier.Qualification.QUALIFIED) {
            status.change(s, Supplier.Qualification.SUSPENDED, who, now, "CRITICAL risk assessment #" + a.getId() + " approved");
        }
    }

    @Override
    protected void describe(SupplierRiskAssessment a, Map<String, Object> v) {
        v.put("supplierCode", refs.supplierCode(a.getSupplierId()));
        v.put("assessedAt", a.getAssessedAt());
        v.put("riskLevel", a.getRiskLevel().name());
        v.put("score", Rules.num(a.getScore()));
        v.put("assessorSubject", a.getAssessorSubject());
        v.put("findings", a.getFindings());
    }

    @Override
    public List<GovernedEntity> parents(SupplierRiskAssessment a) {
        return List.of();   // part of due diligence, before and after the supplier record is approved
    }

    @Override
    public String summary(SupplierRiskAssessment a) {
        return refs.supplierCode(a.getSupplierId()) + " " + a.getRiskLevel() + " risk, " + a.getAssessedAt();
    }
}
