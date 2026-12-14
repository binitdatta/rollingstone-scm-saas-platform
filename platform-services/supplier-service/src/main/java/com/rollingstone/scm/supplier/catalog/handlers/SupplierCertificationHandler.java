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
 * A certificate or insurance of a supplier (ISO 9001, liability insurance ...): number, issuer, validity and the
 * document in object storage. An expired certificate cannot be registered or approved; the qualification of a
 * supplier needs at least one valid one, and the compliance view lists those about to expire.
 */
@Component
public class SupplierCertificationHandler extends DetailHandler<SupplierCertification, Requests.SupplierCertificationRequest> {

    private final SupplierCertification.Repository repository;
    private final SupplierRefs refs;
    private final java.time.Clock clock;

    public SupplierCertificationHandler(Lookups lookups, SupplierCertification.Repository repository, SupplierRefs refs, java.time.Clock clock) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_CERTIFICATION; }
    @Override public Class<Requests.SupplierCertificationRequest> requestType() { return Requests.SupplierCertificationRequest.class; }
    @Override public SupplierCertification.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.options("certificateType", "Certificate type", Rules.CERTIFICATE_TYPES, null).fixed(),
                FieldSpec.text("certificateNumber", "Certificate number", true, null).fixed(),
                FieldSpec.text("issuer", "Issued by", true, "Certification body or insurer").locked(),
                FieldSpec.of("issuedOn", "Issued on", "DATE", true, null).locked(),
                FieldSpec.of("expiresOn", "Expires on", "DATE", false, "Empty = does not expire"),
                FieldSpec.text("documentRef", "Document (object key)", true, "e.g. suppliers/NORTHWIND/iso9001-2026.pdf"));
    }

    @Override
    public SupplierCertification create(String tenantId, Requests.SupplierCertificationRequest r) {
        SupplierCertification c = new SupplierCertification(tenantId);
        fill(c, r);
        return c;
    }

    @Override
    public void apply(SupplierCertification c, Requests.SupplierCertificationRequest r) {
        fill(c, r);
    }

    private void fill(SupplierCertification c, Requests.SupplierCertificationRequest r) {
        Supplier s = refs.supplier(c.getTenantId(), r.supplierCode());
        String type = Rules.oneOf(r.certificateType(), Rules.CERTIFICATE_TYPES, "certificateType");
        LocalDate today = LocalDate.now(clock);
        if (r.issuedOn().isAfter(today)) {
            throw new ApiException.BusinessRule("ISSUED_IN_FUTURE", "issuedOn " + r.issuedOn() + " is in the future");
        }
        if (r.expiresOn() != null && r.expiresOn().isBefore(r.issuedOn())) {
            throw new ApiException.BusinessRule("INVALID_PERIOD", "expiresOn (" + r.expiresOn() + ") is before issuedOn (" + r.issuedOn() + ")");
        }
        if (r.expiresOn() != null && !r.expiresOn().isAfter(today)) {
            throw new ApiException.BusinessRule("CERTIFICATE_EXPIRED", "The certificate expired on " + r.expiresOn() + "; register the renewed one");
        }
        repository.findByTenantIdAndSupplierIdAndCertificateTypeAndCertificateNumber(c.getTenantId(), s.getId(), type, r.certificateNumber().trim())
                .filter(o -> !o.getId().equals(c.getId()))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("CERTIFICATE_EXISTS", s.getCode() + " already has " + type + " " + r.certificateNumber() + " (#" + o.getId() + ")");
                });
        c.update(s.getId(), type, r.certificateNumber().trim(), r.issuer().trim(), r.issuedOn(), r.expiresOn(), r.documentRef().trim());
    }

    @Override
    public void readyToActivate(SupplierCertification c) {
        if (c.getExpiresOn() != null && !c.getExpiresOn().isAfter(LocalDate.now(clock))) {
            throw new ApiException.BusinessRule("CERTIFICATE_EXPIRED", "The certificate expired on " + c.getExpiresOn());
        }
    }

    @Override
    protected void describe(SupplierCertification c, Map<String, Object> v) {
        v.put("supplierCode", refs.supplierCode(c.getSupplierId()));
        v.put("certificateType", c.getCertificateType());
        v.put("certificateNumber", c.getCertificateNumber());
        v.put("issuer", c.getIssuer());
        v.put("issuedOn", c.getIssuedOn());
        v.put("expiresOn", c.getExpiresOn());
        v.put("documentRef", c.getDocumentRef());
    }

    @Override
    public List<GovernedEntity> parents(SupplierCertification c) {
        return List.of();   // collected during due diligence, before the supplier record is approved
    }

    @Override
    public String summary(SupplierCertification c) {
        return refs.supplierCode(c.getSupplierId()) + " " + c.getCertificateType() + " " + c.getCertificateNumber();
    }
}
