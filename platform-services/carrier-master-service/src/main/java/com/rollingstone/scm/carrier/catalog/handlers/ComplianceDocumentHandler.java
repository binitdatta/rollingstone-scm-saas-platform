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
import com.rollingstone.scm.carrier.model.CarrierComplianceDocument;
import com.rollingstone.scm.carrier.model.GovernedEntity;

/**
 * A permit, registration or certificate of a carrier, stored as an object (the key cannot change: a new scan is a new
 * record). An OPERATING_AUTHORITY is needed to qualify the carrier; a HAZMAT_PERMIT to let its services carry dangerous
 * goods. Permits that lapse (hazmat, customs bond, security certification) need an expiry date.
 */
@Component
public class ComplianceDocumentHandler extends DetailHandler<CarrierComplianceDocument, Requests.ComplianceDocumentRequest> {

    private final CarrierComplianceDocument.Repository repository;
    private final CarrierRefs refs;
    private final CarrierQualification qualification;
    private final Clock clock;

    public ComplianceDocumentHandler(Lookups lookups, CarrierComplianceDocument.Repository repository, CarrierRefs refs,
                                     CarrierQualification qualification, Clock clock) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.qualification = qualification;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.COMPLIANCE_DOCUMENT; }
    @Override public Class<Requests.ComplianceDocumentRequest> requestType() { return Requests.ComplianceDocumentRequest.class; }
    @Override public CarrierComplianceDocument.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("carrierCode", "Carrier", MasterType.CARRIER, null).fixed(),
                FieldSpec.options("documentType", "Type", Rules.DOCUMENT_TYPES, "OPERATING_AUTHORITY is needed to qualify").fixed(),
                FieldSpec.text("documentNumber", "Number", true, "e.g. MC-123456").fixed(),
                FieldSpec.of("issuedOn", "Issued on", "DATE", true, "Not in the future"),
                FieldSpec.of("expiresOn", "Expires on", "DATE", false, "Required for hazmat permits, customs bonds and security certifications"),
                FieldSpec.text("objectRef", "Scan (object key)", true, "e.g. carriers/glf/mc-authority.pdf").fixed());
    }

    @Override
    public CarrierComplianceDocument create(String tenantId, Requests.ComplianceDocumentRequest r) {
        Carrier carrier = refs.carrier(tenantId, r.carrierCode());
        String type = Rules.oneOf(r.documentType(), Rules.DOCUMENT_TYPES, "documentType");
        String number = r.documentNumber().trim();
        repository.findByTenantIdAndCarrierId(tenantId, carrier.getId()).stream()
                .filter(o -> o.getDocumentType().equals(type) && o.getDocumentNumber().equals(number)).findFirst()
                .ifPresent(o -> {
                    throw new ApiException.Conflict("DOCUMENT_EXISTS", carrier.getCarrierCode() + " already has " + type + " " + number + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
                });
        CarrierComplianceDocument d = new CarrierComplianceDocument(tenantId);
        d.setCarrierId(carrier.getId());
        d.setDocumentType(type);
        d.setDocumentNumber(number);
        d.setObjectRef(Rules.objectKey(r.objectRef(), "objectRef"));
        fill(d, r);
        return d;
    }

    @Override
    public void apply(CarrierComplianceDocument d, Requests.ComplianceDocumentRequest r) {
        if (!r.objectRef().trim().equals(d.getObjectRef())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [objectRef]. A new scan is a new document");
        }
        fill(d, r);
    }

    private void fill(CarrierComplianceDocument d, Requests.ComplianceDocumentRequest r) {
        if (r.issuedOn().isAfter(LocalDate.now(clock))) {
            throw new ApiException.BusinessRule("ISSUED_IN_FUTURE", "issuedOn " + r.issuedOn() + " is in the future");
        }
        if (r.expiresOn() == null && Rules.EXPIRING_DOCUMENTS.contains(d.getDocumentType())) {
            throw new ApiException.BusinessRule("EXPIRY_REQUIRED", "A " + d.getDocumentType() + " lapses: give expiresOn");
        }
        if (r.expiresOn() != null && !r.expiresOn().isAfter(r.issuedOn())) {
            throw new ApiException.BusinessRule("INVALID_PERIOD", "expiresOn (" + r.expiresOn() + ") must be after issuedOn (" + r.issuedOn() + ")");
        }
        d.setIssuedOn(r.issuedOn());
        d.setExpiresOn(r.expiresOn());
    }

    @Override
    public void readyToActivate(CarrierComplianceDocument d) {
        if (d.getExpiresOn() != null && d.getExpiresOn().isBefore(LocalDate.now(clock))) {
            throw new ApiException.BusinessRule("DOCUMENT_EXPIRED", d.getDocumentType() + " " + d.getDocumentNumber() + " expired on " + d.getExpiresOn());
        }
    }

    @Override
    public void onActivated(CarrierComplianceDocument d, String who, Instant now, String comment, boolean reactivation) {
        qualification.refresh(refs.carrierById(d.getCarrierId()), who, now, d.getDocumentType() + " " + d.getDocumentNumber() + " approved");
    }

    @Override
    public void onDeactivated(CarrierComplianceDocument d, String who, Instant now) {
        qualification.refresh(refs.carrierById(d.getCarrierId()), who, now, d.getDocumentType() + " " + d.getDocumentNumber() + " deactivated");
    }

    @Override
    protected void describe(CarrierComplianceDocument d, Map<String, Object> v) {
        LocalDate today = LocalDate.now(clock);
        v.put("carrierCode", refs.carrierCode(d.getCarrierId()));
        v.put("documentType", d.getDocumentType());
        v.put("documentNumber", d.getDocumentNumber());
        v.put("issuedOn", d.getIssuedOn());
        v.put("expiresOn", d.getExpiresOn());
        v.put("objectRef", d.getObjectRef());
        v.put("valid", d.isActive() && (d.getExpiresOn() == null || !d.getExpiresOn().isBefore(today)));
    }

    @Override
    public List<GovernedEntity> parents(CarrierComplianceDocument d) {
        return List.of(refs.carrierById(d.getCarrierId()));
    }

    @Override
    public String summary(CarrierComplianceDocument d) {
        return refs.carrierCode(d.getCarrierId()) + " " + d.getDocumentType() + " " + d.getDocumentNumber();
    }
}
