package com.rollingstone.scm.customer.catalog.handlers;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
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
import com.rollingstone.scm.customer.model.CustomerDocument;
import com.rollingstone.scm.customer.model.CustomerTaxProfile;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;

/**
 * A document on file for a customer: tax exemption certificate, credit application, contract, identity check. The
 * file lives in document storage; this record holds its key there (objectRef) and its SHA-256, so anyone can prove the
 * file was not changed. The file is the file: objectRef and hash never change (upload a new document instead); only
 * the expiry date may be corrected. Tax exemption certificates must say when they expire.
 */
@Component
public class CustomerDocumentHandler extends DetailHandler<CustomerDocument, Requests.CustomerDocumentRequest> {

    private final CustomerDocument.Repository repository;
    private final CustomerTaxProfile.Repository taxProfiles;
    private final CustomerRefs refs;
    private final Clock clock;

    public CustomerDocumentHandler(Lookups lookups, CustomerDocument.Repository repository, CustomerTaxProfile.Repository taxProfiles,
                                   CustomerRefs refs, Clock clock) {
        super(lookups);
        this.repository = repository;
        this.taxProfiles = taxProfiles;
        this.refs = refs;
        this.clock = clock;
    }

    @Override public MasterType type() { return MasterType.CUSTOMER_DOCUMENT; }
    @Override public Class<Requests.CustomerDocumentRequest> requestType() { return Requests.CustomerDocumentRequest.class; }
    @Override public CustomerDocument.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("customerCode", "Customer", MasterType.CUSTOMER, null).fixed(),
                FieldSpec.options("documentType", "Document type", Rules.DOCUMENT_TYPES, null).fixed(),
                FieldSpec.text("objectRef", "Storage key", true, "e.g. customers/c-midwest-grocers/tax-exemption-2026.pdf").fixed(),
                FieldSpec.text("contentSha256", "SHA-256", true, "64 hex characters (shasum -a 256 file)").fixed(),
                FieldSpec.of("expiresOn", "Expires on", "DATE", false, "Required for a TAX_EXEMPTION_CERTIFICATE"));
    }

    @Override
    public CustomerDocument create(String tenantId, Requests.CustomerDocumentRequest r) {
        Customer c = refs.customer(tenantId, r.customerCode());
        CustomerDocument d = new CustomerDocument(tenantId);
        d.setCustomerId(c.getId());
        d.setDocumentType(Rules.oneOf(r.documentType(), Rules.DOCUMENT_TYPES, "documentType"));
        d.setObjectRef(Rules.objectKey(r.objectRef()));
        d.setContentSha256(Rules.sha256(r.contentSha256()));
        repository.findByTenantIdAndCustomerId(tenantId, c.getId()).stream()
                .filter(o -> Rules.live(o) && Arrays.equals(o.getContentSha256(), d.getContentSha256())).findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("DOCUMENT_EXISTS", "Customer " + c.getCode() + " already has this file on record"
                            + " (#" + o.getId() + ", " + o.getDocumentType() + ", same SHA-256)");
                });
        if (r.expiresOn() != null && r.expiresOn().isBefore(LocalDate.now(clock.withZone(ZoneOffset.UTC)))) {
            throw new ApiException.BusinessRule("DOCUMENT_EXPIRED", "The document expired on " + r.expiresOn() + "; file a current one");
        }
        fill(d, r);
        return d;
    }

    @Override
    public void apply(CustomerDocument d, Requests.CustomerDocumentRequest r) {
        fill(d, r);
    }

    private void fill(CustomerDocument d, Requests.CustomerDocumentRequest r) {
        if ("TAX_EXEMPTION_CERTIFICATE".equals(d.getDocumentType()) && r.expiresOn() == null) {
            throw new ApiException.BusinessRule("EXPIRY_REQUIRED", "A tax exemption certificate must say when it expires (expiresOn)");
        }
        if (d.getId() != null && r.expiresOn() != null) {
            taxProfiles.findByTenantIdAndExemptionDocumentRef(d.getTenantId(), String.valueOf(d.getId())).stream()
                    .filter(p -> Rules.live(p) && (p.getValidTo() == null || p.getValidTo().isAfter(r.expiresOn())))
                    .findFirst().ifPresent(p -> {
                        throw new ApiException.BusinessRule("EXEMPTION_OUTLASTS_CERTIFICATE", "Tax profile #" + p.getId() + " relies on this"
                                + " certificate until " + (p.getValidTo() == null ? "further notice" : p.getValidTo()) + "; end it first");
                    });
        }
        d.setExpiresOn(r.expiresOn());
    }

    @Override
    protected void describe(CustomerDocument d, Map<String, Object> v) {
        v.put("customerCode", refs.customerCode(d.getCustomerId()));
        v.put("documentType", d.getDocumentType());
        v.put("objectRef", d.getObjectRef());
        v.put("contentSha256", Rules.hex(d.getContentSha256()));
        v.put("expiresOn", d.getExpiresOn());
    }

    @Override
    public List<GovernedEntity> parents(CustomerDocument d) {
        return List.of(refs.customerById(d.getCustomerId()));
    }

    @Override
    public long activeDependents(CustomerDocument d) {
        return taxProfiles.findByTenantIdAndExemptionDocumentRef(d.getTenantId(), String.valueOf(d.getId())).stream()
                .filter(p -> p.getLifecycleStatus() == Lifecycle.ACTIVE)
                .count();
    }

    @Override
    public String summary(CustomerDocument d) {
        return refs.customerCode(d.getCustomerId()) + " " + d.getDocumentType() + " " + d.getObjectRef();
    }
}
