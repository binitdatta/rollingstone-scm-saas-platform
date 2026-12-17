package com.rollingstone.scm.carrier.catalog.handlers;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.change.BusinessAudit;
import com.rollingstone.scm.carrier.change.ChangeRecorder;
import com.rollingstone.scm.carrier.change.MasterDataService;
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.Carrier.QualificationStatus;
import com.rollingstone.scm.carrier.model.CarrierComplianceDocument;
import com.rollingstone.scm.carrier.model.CarrierInsurance;
import com.rollingstone.scm.carrier.model.GovernedEntity.Lifecycle;

/**
 * Whether the tenant may tender freight to a carrier: its qualification status. An ACTIVE carrier is APPROVED while it
 * has ACTIVE CARGO and AUTO_LIABILITY insurance in force and an ACTIVE, unexpired OPERATING_AUTHORITY. When one of them
 * goes (deactivated), an APPROVED carrier becomes SUSPENDED; when they are back, APPROVED again. A carrier whose record
 * was rejected is REJECTED until it is approved after all.
 *
 * <p>The status is recomputed when the carrier, an insurance policy or a compliance document is approved or deactivated
 * (recorded as CarrierQualificationChanged). A policy that simply runs out is not a change anyone makes: the read
 * models therefore check the dates again on the day they answer ({@link #missing}).
 */
@Component
public class CarrierQualification {

    private final Carrier.Repository carriers;
    private final CarrierInsurance.Repository insurance;
    private final CarrierComplianceDocument.Repository documents;
    private final ChangeRecorder recorder;
    private final CarrierHandler carrierHandler;
    private final Clock clock;

    public CarrierQualification(Carrier.Repository carriers, CarrierInsurance.Repository insurance, CarrierComplianceDocument.Repository documents,
                                ChangeRecorder recorder, @Lazy CarrierHandler carrierHandler, Clock clock) {
        this.carriers = carriers;
        this.insurance = insurance;
        this.documents = documents;
        this.recorder = recorder;
        this.carrierHandler = carrierHandler;
        this.clock = clock;
    }

    /** What keeps the carrier from being qualified on a day; empty = nothing. */
    public List<String> missing(Carrier c, LocalDate day) {
        List<String> missing = new ArrayList<>();
        for (String coverage : Rules.REQUIRED_COVERAGE) {
            boolean inForce = insurance.findByTenantIdAndCarrierId(c.getTenantId(), c.getId()).stream()
                    .anyMatch(i -> i.isActive() && i.getCoverageType().equals(coverage) && Rules.covers(i.getValidFrom(), i.getValidTo(), day));
            if (!inForce) {
                missing.add("no " + coverage + " insurance in force on " + day);
            }
        }
        if (!authorized(c, day)) {
            missing.add("no valid " + Rules.OPERATING_AUTHORITY + " on " + day);
        }
        return missing;
    }

    public boolean authorized(Carrier c, LocalDate day) {
        return hasDocument(c, Rules.OPERATING_AUTHORITY, day);
    }

    /** An ACTIVE document of the type that was issued and has not expired on the day. */
    public boolean hasDocument(Carrier c, String type, LocalDate day) {
        return documents.findByTenantIdAndCarrierId(c.getTenantId(), c.getId()).stream()
                .anyMatch(d -> d.isActive() && d.getDocumentType().equals(type) && !d.getIssuedOn().isAfter(day)
                        && (d.getExpiresOn() == null || !d.getExpiresOn().isBefore(day)));
    }

    /** The status the carrier should have now (see the class comment). */
    public QualificationStatus expected(Carrier c) {
        QualificationStatus current = c.getQualificationStatus();
        if (c.getLifecycleStatus() != Lifecycle.ACTIVE) {
            return current;
        }
        if (missing(c, LocalDate.now(clock)).isEmpty()) {
            return QualificationStatus.APPROVED;
        }
        return switch (current) {
            case APPROVED -> QualificationStatus.SUSPENDED;
            case REJECTED -> QualificationStatus.PENDING;
            default -> current;
        };
    }

    /** Recomputes after insurance or a document changed; records CarrierQualificationChanged when the status moved. */
    public void refresh(Carrier c, String who, Instant now, String why) {
        QualificationStatus from = c.getQualificationStatus();
        QualificationStatus to = expected(c);
        if (from == to) {
            return;
        }
        c.setQualificationStatus(to);
        c.touch(who, now);
        carriers.saveAndFlush(c);
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("from", from == null ? null : from.name());
        change.put("to", to.name());
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("qualificationStatus", change);
        String reason = to == QualificationStatus.APPROVED ? why
                : why + "; " + String.join(", ", missing(c, LocalDate.now(clock)));
        recorder.record(MasterType.CARRIER, c, c.getCarrierCode(), BusinessAudit.Operation.UPDATE, "QualificationChanged", changes, reason,
                MasterDataService.redact(carrierHandler, carrierHandler.view(c)));
    }
}
