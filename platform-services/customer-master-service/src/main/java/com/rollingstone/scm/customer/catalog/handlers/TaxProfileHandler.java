package com.rollingstone.scm.customer.catalog.handlers;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.customer.catalog.DetailHandler;
import com.rollingstone.scm.customer.catalog.FieldSpec;
import com.rollingstone.scm.customer.catalog.Lookups;
import com.rollingstone.scm.customer.catalog.MasterType;
import com.rollingstone.scm.customer.catalog.Requests;
import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.CustomerAccount;
import com.rollingstone.scm.customer.model.CustomerDocument;
import com.rollingstone.scm.customer.model.CustomerTaxProfile;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.remote.OwnerServices;
import com.rollingstone.scm.customer.remote.OwnerServices.Ref;

/**
 * How an account is taxed in a jurisdiction (a country, US, or a subdivision, US-IL) for a period: the tax
 * classification from reference data (US-TAXABLE, US-EXEMPT-RESALE, DE-VAT-STANDARD...). An exempt classification needs
 * the exemption certificate on file (exemptionDocumentRef = the id of the customer's TAX_EXEMPTION_CERTIFICATE
 * document), and the exemption cannot outlast it. One profile per account and jurisdiction at a time.
 */
@Component
public class TaxProfileHandler extends DetailHandler<CustomerTaxProfile, Requests.TaxProfileRequest> {

    private final CustomerTaxProfile.Repository repository;
    private final CustomerDocument.Repository documents;
    private final CustomerRefs refs;
    private final OwnerServices owners;

    public TaxProfileHandler(Lookups lookups, CustomerTaxProfile.Repository repository, CustomerDocument.Repository documents,
                             CustomerRefs refs, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.documents = documents;
        this.refs = refs;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.TAX_PROFILE; }
    @Override public Class<Requests.TaxProfileRequest> requestType() { return Requests.TaxProfileRequest.class; }
    @Override public CustomerTaxProfile.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("accountNumber", "Account number", true, null).fixed(),
                FieldSpec.text("jurisdictionCode", "Jurisdiction", true, "Country (US) or subdivision (US-IL)").fixed(),
                FieldSpec.text("taxClassCode", "Tax classification", true, "From reference data, e.g. US-EXEMPT-RESALE").locked(),
                FieldSpec.text("exemptionDocumentRef", "Exemption certificate (document id)", false,
                        "Required for an EXEMPT classification: the id of the customer's TAX_EXEMPTION_CERTIFICATE document"),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null).locked(),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open-ended"));
    }

    @Override
    public CustomerTaxProfile create(String tenantId, Requests.TaxProfileRequest r) {
        CustomerTaxProfile p = new CustomerTaxProfile(tenantId);
        CustomerAccount a = refs.account(tenantId, r.accountNumber());
        p.setAccountId(a.getId());
        p.setJurisdictionCode(r.jurisdictionCode());
        fill(p, r);
        return p;
    }

    @Override
    public void apply(CustomerTaxProfile p, Requests.TaxProfileRequest r) {
        fill(p, r);
    }

    private void fill(CustomerTaxProfile p, Requests.TaxProfileRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        String taxClass = r.taxClassCode().trim().toUpperCase(Locale.ROOT);
        String country = p.getJurisdictionCode().substring(0, 2);
        if (!taxClass.startsWith(country + "-")) {
            throw new ApiException.BusinessRule("TAX_CLASS_JURISDICTION_MISMATCH", "Tax classification " + taxClass
                    + " is not one of " + country + " (classifications start with their country, e.g. " + country + "-TAXABLE)");
        }
        repository.findByTenantIdAndAccountId(p.getTenantId(), p.getAccountId()).stream()
                .filter(o -> !o.getId().equals(p.getId()) && o.getJurisdictionCode().equals(p.getJurisdictionCode())
                        && (Rules.live(o) || o.getValidFrom().equals(r.validFrom()))
                        && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("TAX_PROFILE_OVERLAP", "Account " + refs.accountNumber(p.getAccountId())
                            + " is already taxed as " + o.getTaxClassRef() + " in " + o.getJurisdictionCode() + " from " + o.getValidFrom()
                            + (o.getValidTo() == null ? " (open-ended)" : " to " + o.getValidTo()) + " (#" + o.getId() + ")");
                });
        String docRef = blankToNull(r.exemptionDocumentRef());
        if (taxClass.contains("EXEMPT")) {
            if (docRef == null) {
                throw new ApiException.BusinessRule("EXEMPTION_DOCUMENT_REQUIRED", taxClass + " is an exemption: give the id of the"
                        + " customer's TAX_EXEMPTION_CERTIFICATE document in exemptionDocumentRef (add it under Documents first)");
            }
            CustomerAccount account = refs.accountById(p.getAccountId());
            CustomerDocument doc = parseId(docRef).flatMap(id -> documents.findByTenantIdAndId(p.getTenantId(), id))
                    .filter(d -> d.getCustomerId().equals(account.getCustomerId()) && Rules.live(d))
                    .orElseThrow(() -> CustomerRefs.unknown("exemptionDocumentRef", "customer " + refs.customerCode(account.getCustomerId())
                            + " has no document #" + docRef));
            if (!"TAX_EXEMPTION_CERTIFICATE".equals(doc.getDocumentType())) {
                throw new ApiException.BusinessRule("NOT_AN_EXEMPTION_CERTIFICATE", "Document #" + docRef + " is a "
                        + doc.getDocumentType() + ", not a TAX_EXEMPTION_CERTIFICATE");
            }
            if (doc.getExpiresOn() != null && (r.validTo() == null || r.validTo().isAfter(doc.getExpiresOn()))) {
                throw new ApiException.BusinessRule("EXEMPTION_OUTLASTS_CERTIFICATE", "The certificate expires on " + doc.getExpiresOn()
                        + "; the exemption must end by then (validTo " + (r.validTo() == null ? "is open-ended" : r.validTo()) + ")");
            }
        } else if (docRef != null) {
            throw new ApiException.BusinessRule("EXEMPTION_DOCUMENT_NOT_ALLOWED", "Only an EXEMPT classification carries an exemption certificate");
        }
        List<Ref> check = new ArrayList<>();
        if (!taxClass.equals(p.getTaxClassRef())) {
            check.add(Ref.taxClassification(taxClass, "taxClassCode"));
        }
        if (p.getId() == null) {
            check.add(p.getJurisdictionCode().length() == 2 ? Ref.country(p.getJurisdictionCode(), "jurisdictionCode")
                    : Ref.subdivision(p.getJurisdictionCode(), "jurisdictionCode"));
        }
        owners.requireActive(p.getTenantId(), check);
        p.setTaxClassRef(taxClass);
        p.setExemptionDocumentRef(docRef);
        p.setValidFrom(r.validFrom());
        p.setValidTo(r.validTo());
    }

    @Override
    protected void describe(CustomerTaxProfile p, Map<String, Object> v) {
        v.put("accountNumber", refs.accountNumber(p.getAccountId()));
        v.put("jurisdictionCode", p.getJurisdictionCode());
        v.put("taxClassCode", p.getTaxClassRef());
        v.put("exemptionDocumentRef", p.getExemptionDocumentRef());
        v.put("validFrom", p.getValidFrom());
        v.put("validTo", p.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(CustomerTaxProfile p) {
        List<GovernedEntity> parents = new ArrayList<>(List.of(refs.accountById(p.getAccountId())));
        parseId(p.getExemptionDocumentRef()).flatMap(id -> documents.findByTenantIdAndId(p.getTenantId(), id)).ifPresent(parents::add);
        return parents;
    }

    @Override
    public String summary(CustomerTaxProfile p) {
        return refs.accountNumber(p.getAccountId()) + " " + p.getJurisdictionCode() + " " + p.getTaxClassRef();
    }
}
