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
 * The payment terms agreed between a supplier and one of the tenant's legal entities, per currency (NET30 for ACME-US
 * in USD, NET60 for ACME-DE in EUR). Legal entity from enterprise-service; payment term and currency from
 * reference-data-service. Accounts payable reads them when an invoice arrives.
 */
@Component
public class SupplierPaymentTermHandler extends DetailHandler<SupplierPaymentTerm, Requests.SupplierPaymentTermRequest> {

    private final SupplierPaymentTerm.Repository repository;
    private final SupplierRefs refs;
    private final OwnerServices owners;

    public SupplierPaymentTermHandler(Lookups lookups, SupplierPaymentTerm.Repository repository, SupplierRefs refs, OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_PAYMENT_TERM; }
    @Override public Class<Requests.SupplierPaymentTermRequest> requestType() { return Requests.SupplierPaymentTermRequest.class; }
    @Override public SupplierPaymentTerm.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.text("legalEntityCode", "Paying legal entity", true, "From enterprise data, e.g. ACME-US").fixed(),
                FieldSpec.text("currencyCode", "Currency", true, "ISO 4217").fixed(),
                FieldSpec.text("paymentTermCode", "Payment term", true, "From reference data, e.g. NET30, 2_10_NET30").locked());
    }

    @Override
    public SupplierPaymentTerm create(String tenantId, Requests.SupplierPaymentTermRequest r) {
        SupplierPaymentTerm t = new SupplierPaymentTerm(tenantId);
        fill(t, r);
        return t;
    }

    @Override
    public void apply(SupplierPaymentTerm t, Requests.SupplierPaymentTermRequest r) {
        fill(t, r);
    }

    private void fill(SupplierPaymentTerm t, Requests.SupplierPaymentTermRequest r) {
        Supplier s = refs.supplier(t.getTenantId(), r.supplierCode());
        repository.findByTenantIdAndSupplierIdAndLegalEntityRefAndCurrencyCode(t.getTenantId(), s.getId(), r.legalEntityCode(), r.currencyCode())
                .filter(o -> !o.getId().equals(t.getId()))
                .ifPresent(o -> {
                    throw new ApiException.Conflict("PAYMENT_TERM_EXISTS", s.getCode() + " already has payment terms with " + r.legalEntityCode()
                            + " in " + r.currencyCode() + " (#" + o.getId() + ", " + o.getPaymentTermRef() + ")");
                });
        List<Ref> check = new ArrayList<>();
        if (!r.legalEntityCode().equals(t.getLegalEntityRef())) {
            check.add(Ref.legalEntity(r.legalEntityCode(), "legalEntityCode"));
        }
        if (!r.currencyCode().equals(t.getCurrencyCode())) {
            check.add(Ref.currency(r.currencyCode(), "currencyCode"));
        }
        if (!r.paymentTermCode().equals(t.getPaymentTermRef())) {
            check.add(Ref.paymentTerm(r.paymentTermCode(), "paymentTermCode"));
        }
        owners.requireActive(t.getTenantId(), check);
        t.update(s.getId(), r.legalEntityCode(), r.paymentTermCode(), r.currencyCode());
    }

    @Override
    protected void describe(SupplierPaymentTerm t, Map<String, Object> v) {
        v.put("supplierCode", refs.supplierCode(t.getSupplierId()));
        v.put("legalEntityCode", t.getLegalEntityRef());
        v.put("currencyCode", t.getCurrencyCode());
        v.put("paymentTermCode", t.getPaymentTermRef());
    }

    @Override
    public List<GovernedEntity> parents(SupplierPaymentTerm t) {
        return List.of(refs.supplierById(t.getSupplierId()));
    }

    @Override
    public String summary(SupplierPaymentTerm t) {
        return refs.supplierCode(t.getSupplierId()) + " " + t.getPaymentTermRef() + " with " + t.getLegalEntityRef() + " in " + t.getCurrencyCode();
    }
}
