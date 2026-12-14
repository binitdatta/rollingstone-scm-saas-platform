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
 * A commercial agreement with a supplier, identified by number and revision. The buying legal entity is checked with
 * enterprise-service and the currency with reference-data-service. Approval is the contract's own status (DRAFT ->
 * APPROVED) and needs a QUALIFIED supplier; deactivation TERMINATES it for good (a new revision replaces it). Pending
 * or approved revisions of one contract may not overlap in time. Prices hang on an approved contract.
 */
@Component
public class SupplierContractHandler extends DetailHandler<SupplierContract, Requests.SupplierContractRequest> {

    private final SupplierContract.Repository repository;
    private final SupplierRefs refs;
    private final SupplierItemPrice.Repository prices;
    private final OwnerServices owners;

    public SupplierContractHandler(Lookups lookups, SupplierContract.Repository repository, SupplierRefs refs, SupplierItemPrice.Repository prices,
                                   OwnerServices owners) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.prices = prices;
        this.owners = owners;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_CONTRACT; }
    @Override public Class<Requests.SupplierContractRequest> requestType() { return Requests.SupplierContractRequest.class; }
    @Override public SupplierContract.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.text("contractNumber", "Contract number", true, "e.g. NW-2027-01").fixed(),
                FieldSpec.number("revision", "Revision", false, "Empty = the next revision").fixed(),
                FieldSpec.text("legalEntityCode", "Buying legal entity", true, "From enterprise data, e.g. ACME-US").locked(),
                FieldSpec.text("currencyCode", "Currency", true, "ISO 4217, checked with reference data").locked(),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null).locked(),
                FieldSpec.of("validTo", "Valid until (exclusive)", "DATE", false, "Empty = open-ended; may be shortened while ACTIVE"),
                FieldSpec.text("documentRef", "Signed document (object key)", false, null));
    }

    @Override
    public SupplierContract create(String tenantId, Requests.SupplierContractRequest r) {
        Supplier s = refs.supplier(tenantId, r.supplierCode());
        List<SupplierContract> revisions = repository.findByTenantIdAndSupplierIdAndContractNumber(tenantId, s.getId(), r.contractNumber());
        int next = revisions.stream().mapToInt(SupplierContract::getRevision).max().orElse(0) + 1;
        if (r.revision() != null && r.revision() != next) {
            throw new ApiException.BusinessRule("REVISION_NOT_NEXT", "The next revision of " + r.contractNumber() + " is " + next
                    + " (got " + r.revision() + "); leave revision empty to get it");
        }
        SupplierContract c = new SupplierContract(tenantId);
        c.contractStatus(SupplierContract.ContractStatus.DRAFT);
        fill(c, s, r, next);
        return c;
    }

    @Override
    public void apply(SupplierContract c, Requests.SupplierContractRequest r) {
        Supplier s = refs.supplier(c.getTenantId(), r.supplierCode());
        if (r.revision() != null && !r.revision().equals(c.getRevision())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [revision]");
        }
        fill(c, s, r, c.getRevision());
    }

    private void fill(SupplierContract c, Supplier s, Requests.SupplierContractRequest r, int revision) {
        Rules.period(r.validFrom(), r.validTo(), "validFrom", "validTo");
        for (SupplierContract o : repository.findByTenantIdAndSupplierIdAndContractNumber(c.getTenantId(), s.getId(), r.contractNumber())) {
            if ((c.getId() == null || !o.getId().equals(c.getId())) && Rules.PENDING_OR_ACTIVE.contains(o.getLifecycleStatus())
                    && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo())) {
                throw new ApiException.Conflict("PERIOD_OVERLAP", "Revision " + o.getRevision() + " of " + r.contractNumber() + " runs from "
                        + o.getValidFrom() + (o.getValidTo() == null ? " (open-ended)" : " until " + o.getValidTo())
                        + "; end it before this revision starts, or terminate it");
            }
        }
        List<Ref> check = new ArrayList<>();
        if (!r.legalEntityCode().equals(c.getLegalEntityRef())) {
            check.add(Ref.legalEntity(r.legalEntityCode(), "legalEntityCode"));
        }
        if (!r.currencyCode().equals(c.getCurrencyCode())) {
            check.add(Ref.currency(r.currencyCode(), "currencyCode"));
        }
        owners.requireActive(c.getTenantId(), check);
        c.update(s.getId(), r.contractNumber(), revision, r.legalEntityCode(), r.currencyCode(), r.validFrom(), r.validTo(), blankToNull(r.documentRef()));
    }

    @Override
    public void readyToActivate(SupplierContract c) {
        if (c.getContractStatus() == SupplierContract.ContractStatus.TERMINATED) {
            throw new ApiException.BusinessRule("CONTRACT_TERMINATED", "Contract " + c.getContractNumber() + " rev " + c.getRevision()
                    + " was terminated; create the next revision instead");
        }
        Supplier s = refs.supplierById(c.getSupplierId());
        if (s.getQualificationStatus() != Supplier.Qualification.QUALIFIED) {
            throw new ApiException.BusinessRule("SUPPLIER_NOT_QUALIFIED", "Supplier " + s.getCode() + " is " + s.getQualificationStatus()
                    + "; contracts are approved only with QUALIFIED suppliers");
        }
    }

    @Override
    public void onActivated(SupplierContract c, String who, Instant now, String comment, boolean reactivation) {
        c.contractStatus(SupplierContract.ContractStatus.APPROVED);
    }

    @Override
    public void onDeactivated(SupplierContract c, String who, Instant now) {
        c.contractStatus(SupplierContract.ContractStatus.TERMINATED);
    }

    @Override
    public long activeDependents(SupplierContract c) {
        return prices.countByTenantIdAndContractIdAndLifecycleStatus(c.getTenantId(), c.getId(), Lifecycle.ACTIVE);
    }

    @Override
    protected void describe(SupplierContract c, Map<String, Object> v) {
        v.put("supplierCode", refs.supplierCode(c.getSupplierId()));
        v.put("contractNumber", c.getContractNumber());
        v.put("revision", c.getRevision());
        v.put("legalEntityCode", c.getLegalEntityRef());
        v.put("currencyCode", c.getCurrencyCode());
        v.put("validFrom", c.getValidFrom());
        v.put("validTo", c.getValidTo());
        v.put("documentRef", c.getDocumentRef());
        v.put("contractStatus", c.getContractStatus().name());
    }

    @Override
    public List<GovernedEntity> parents(SupplierContract c) {
        return List.of(refs.supplierById(c.getSupplierId()));
    }

    @Override
    public String summary(SupplierContract c) {
        return refs.supplierCode(c.getSupplierId()) + " " + c.getContractNumber() + " rev " + c.getRevision() + " (" + c.getContractStatus() + ")";
    }
}
