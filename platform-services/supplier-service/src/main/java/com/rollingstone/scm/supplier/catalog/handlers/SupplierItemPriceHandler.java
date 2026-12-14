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
 * A contract price of a sourced item, per purchase unit: from a minimum quantity (a quantity break: 1+ at 10.00,
 * 100+ at 9.20), in the contract's currency, for a window inside the contract's validity. Price windows of the same
 * item, contract and break may not overlap. Only the end of an ACTIVE price may change: a new price is a new record.
 */
@Component
public class SupplierItemPriceHandler extends DetailHandler<SupplierItemPrice, Requests.SupplierItemPriceRequest> {

    private final SupplierItemPrice.Repository repository;
    private final SupplierRefs refs;

    public SupplierItemPriceHandler(Lookups lookups, SupplierItemPrice.Repository repository, SupplierRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.SUPPLIER_ITEM_PRICE; }
    @Override public Class<Requests.SupplierItemPriceRequest> requestType() { return Requests.SupplierItemPriceRequest.class; }
    @Override public SupplierItemPrice.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("supplierCode", "Supplier", MasterType.SUPPLIER, null).fixed(),
                FieldSpec.text("supplierSku", "Supplier's SKU", true, null).fixed(),
                FieldSpec.text("contractNumber", "Contract number", true, null).fixed(),
                FieldSpec.number("contractRevision", "Contract revision", true, null).fixed(),
                FieldSpec.decimal("minimumQuantity", "From quantity (purchase units)", true, "Quantity break, at least the minimum order").fixed(),
                FieldSpec.decimal("unitPrice", "Price per purchase unit", true, "In the contract's currency").locked(),
                FieldSpec.of("validFrom", "Valid from", "DATETIME", true, "ISO instant, e.g. 2027-01-01T00:00:00Z").fixed(),
                FieldSpec.of("validTo", "Valid until (exclusive)", "DATETIME", false, "Empty = until the contract ends"));
    }

    @Override
    public SupplierItemPrice create(String tenantId, Requests.SupplierItemPriceRequest r) {
        SupplierItemPrice p = new SupplierItemPrice(tenantId);
        fill(p, r);
        return p;
    }

    @Override
    public void apply(SupplierItemPrice p, Requests.SupplierItemPriceRequest r) {
        fill(p, r);
    }

    private void fill(SupplierItemPrice p, Requests.SupplierItemPriceRequest r) {
        Supplier s = refs.supplier(p.getTenantId(), r.supplierCode());
        SupplierItem item = refs.item(s, r.supplierSku());
        SupplierContract contract = refs.contract(s, r.contractNumber(), r.contractRevision());
        if (r.minimumQuantity().compareTo(item.getMinimumOrderQty()) < 0) {
            throw new ApiException.BusinessRule("BELOW_MINIMUM_ORDER", "A price from " + Rules.plain(r.minimumQuantity()) + " can never apply: "
                    + item.getSupplierSku() + " is ordered in at least " + Rules.plain(item.getMinimumOrderQty()) + " " + item.getPurchaseUomRef());
        }
        Rules.period(r.validFrom(), r.validTo());
        Instant contractFrom = contract.getValidFrom().atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant contractTo = contract.getValidTo() == null ? null : contract.getValidTo().atStartOfDay(ZoneOffset.UTC).toInstant();
        boolean inside = !r.validFrom().isBefore(contractFrom)
                && (contractTo == null || (r.validTo() != null && !r.validTo().isAfter(contractTo)));
        if (!inside) {
            throw new ApiException.BusinessRule("PRICE_OUTSIDE_CONTRACT", "The price must lie within contract " + contract.getContractNumber() + " rev "
                    + contract.getRevision() + " (" + contract.getValidFrom() + (contract.getValidTo() == null ? ", open-ended" : " until " + contract.getValidTo())
                    + ")" + (contractTo != null && r.validTo() == null ? "; give validTo, at the latest the contract's end" : ""));
        }
        for (SupplierItemPrice o : repository.findByTenantIdAndSupplierItemId(p.getTenantId(), item.getId())) {
            if ((p.getId() == null || !o.getId().equals(p.getId())) && Rules.live(o) && o.getContractId().equals(contract.getId())
                    && o.getMinimumQuantity().compareTo(r.minimumQuantity()) == 0
                    && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo())) {
                throw new ApiException.Conflict("PERIOD_OVERLAP", "A price from " + Rules.plain(o.getMinimumQuantity()) + " already applies from "
                        + o.getValidFrom() + (o.getValidTo() == null ? " (open-ended)" : " until " + o.getValidTo()) + " (#" + o.getId() + "); end it first");
            }
        }
        p.update(s.getId(), item.getId(), contract.getId(), contract.getCurrencyCode(), r.minimumQuantity(), r.unitPrice(), r.validFrom(), r.validTo());
    }

    @Override
    protected void describe(SupplierItemPrice p, Map<String, Object> v) {
        SupplierItem item = refs.itemById(p.getSupplierItemId());
        SupplierContract c = refs.contractById(p.getContractId());
        v.put("supplierCode", refs.supplierCode(p.getSupplierId()));
        v.put("supplierSku", item.getSupplierSku());
        v.put("itemCode", item.getItemRef());
        v.put("purchaseUomCode", item.getPurchaseUomRef());
        v.put("contractNumber", c.getContractNumber());
        v.put("contractRevision", c.getRevision());
        v.put("currencyCode", p.getCurrencyCode());
        v.put("minimumQuantity", Rules.num(p.getMinimumQuantity()));
        v.put("unitPrice", Rules.num(p.getUnitPrice()));
        v.put("validFrom", p.getValidFrom());
        v.put("validTo", p.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(SupplierItemPrice p) {
        return List.of(refs.itemById(p.getSupplierItemId()), refs.contractById(p.getContractId()));
    }

    @Override
    public String summary(SupplierItemPrice p) {
        return refs.itemById(p.getSupplierItemId()).getSupplierSku() + " from " + Rules.plain(p.getMinimumQuantity()) + " at "
                + Rules.plain(p.getUnitPrice()) + " " + p.getCurrencyCode();
    }
}
