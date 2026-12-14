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
 * Where a supplier is paid. The account number itself lives at the payment provider; this record holds the
 * provider's token and the account masked to its last 4 characters. Controls against payment fraud:
 * <ul>
 *   <li>bank details are never edited: a change of account is a new record, approved by a second person;</li>
 *   <li>approval verifies them (VERIFIED), rejection marks them REJECTED for good;</li>
 *   <li>only QUALIFIED suppliers get verified bank details, and only one ACTIVE set per currency;</li>
 *   <li>the provider token is "[redacted]" in history and events.</li>
 * </ul>
 */
@Component
public class SupplierBankReferenceHandler extends DetailHandler<SupplierBankReference, Requests.SupplierBankReferenceRequest> {

    private final SupplierBankReference.Repository repository;
    private final SupplierRefs refs;
    private final OwnerServices owners;

    public SupplierBankReferenceHandler(Lookups lookups, SupplierBankReference.Repository repository, SupplierRefs refs, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_BANK_REFERENCE; }
    @Override public Class<Requests.SupplierBankReferenceRequest> requestType() { return Requests.SupplierBankReferenceRequest.class; }
    @Override public SupplierBankReference.Repository repository() { return repository; }
    @Override public boolean updatable() { return false; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.text("paymentProviderRef", "Payment provider token", true, "provider:token, e.g. payhub:ba_7Qk2Lm9X").fixed(),
                FieldSpec.text("maskedAccount", "Account (masked)", true, "Last 4 only: ****6789 or DE89****3000").fixed(),
                FieldSpec.text("currencyCode", "Currency", true, "ISO 4217").fixed());
    }

    @Override
    public SupplierBankReference create(String tenantId, Requests.SupplierBankReferenceRequest r) {
        Supplier s = refs.supplier(tenantId, r.supplierCode());
        Rules.maskedAccount(r.maskedAccount());
        repository.findByTenantIdAndSupplierIdAndPaymentProviderRef(tenantId, s.getId(), r.paymentProviderRef()).ifPresent(o -> {
            throw new ApiException.Conflict("BANK_REFERENCE_EXISTS", s.getCode() + " already has these bank details (#" + o.getId() + ")");
        });
        owners.requireActive(tenantId, List.of(Ref.currency(r.currencyCode(), "currencyCode")));
        SupplierBankReference b = new SupplierBankReference(tenantId);
        b.update(s.getId(), r.paymentProviderRef(), r.maskedAccount().trim(), r.currencyCode());
        b.verify(SupplierBankReference.Verification.PENDING);
        return b;
    }

    @Override
    public void apply(SupplierBankReference b, Requests.SupplierBankReferenceRequest r) {
        throw new ApiException.BusinessRule("NOT_UPDATABLE", "Bank details are never edited: register the new account (a second person"
                + " verifies it) and deactivate the old one");
    }

    @Override
    public void readyToActivate(SupplierBankReference b) {
        if (b.getVerificationStatus() == SupplierBankReference.Verification.REJECTED) {
            throw new ApiException.BusinessRule("BANK_DETAILS_REJECTED", "These bank details were rejected; register new ones");
        }
        Supplier s = refs.supplierById(b.getSupplierId());
        if (s.getQualificationStatus() != Supplier.Qualification.QUALIFIED) {
            throw new ApiException.BusinessRule("SUPPLIER_NOT_QUALIFIED", "Supplier " + s.getCode() + " is " + s.getQualificationStatus()
                    + "; only QUALIFIED suppliers get verified bank details");
        }
        repository.findByTenantIdAndSupplierId(b.getTenantId(), b.getSupplierId()).stream()
                .filter(o -> !o.getId().equals(b.getId()) && o.isActive() && o.getCurrencyCode().equals(b.getCurrencyCode()))
                .findFirst().ifPresent(o -> {
                    throw new ApiException.Conflict("BANK_DETAILS_ACTIVE_EXISTS", s.getCode() + " is already paid in " + b.getCurrencyCode()
                            + " to " + o.getMaskedAccount() + " (#" + o.getId() + "); deactivate that one first");
                });
    }

    @Override
    public void onActivated(SupplierBankReference b, String who, Instant now, String comment, boolean reactivation) {
        b.verify(SupplierBankReference.Verification.VERIFIED);
    }

    @Override
    public void onRejected(SupplierBankReference b, String who, Instant now, String comment) {
        b.verify(SupplierBankReference.Verification.REJECTED);
    }

    @Override
    protected void describe(SupplierBankReference b, Map<String, Object> v) {
        v.put("supplierCode", refs.supplierCode(b.getSupplierId()));
        v.put("paymentProviderRef", b.getPaymentProviderRef());
        v.put("maskedAccount", b.getMaskedAccount());
        v.put("currencyCode", b.getCurrencyCode());
        v.put("verificationStatus", b.getVerificationStatus().name());
    }

    @Override
    public List<GovernedEntity> parents(SupplierBankReference b) {
        return List.of(refs.supplierById(b.getSupplierId()));
    }

    @Override
    public Set<String> redactedFields() {
        return Set.of("paymentProviderRef");
    }

    @Override
    public String summary(SupplierBankReference b) {
        return refs.supplierCode(b.getSupplierId()) + " " + b.getCurrencyCode() + " " + b.getMaskedAccount() + " (" + b.getVerificationStatus() + ")";
    }
}
