package com.rollingstone.scm.reference.catalog.handlers;

import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.rollingstone.scm.reference.catalog.CodedHandler;
import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.model.PaymentTerm;

/** Payment terms. Days and discount are locked once ACTIVE: open invoices were priced with them. */
@Component
public class PaymentTermHandler extends CodedHandler<PaymentTerm, Requests.PaymentTermRequest> {

    private final PaymentTerm.Repository repository;

    public PaymentTermHandler(Lookups lookups, PaymentTerm.Repository repository) {
        super(lookups);
        this.repository = repository;
    }

    @Override
    public RefType type() {
        return RefType.PAYMENT_TERM;
    }

    @Override
    public Class<Requests.PaymentTermRequest> requestType() {
        return Requests.PaymentTermRequest.class;
    }

    @Override
    public PaymentTerm.Repository repository() {
        return repository;
    }

    @Override
    protected PaymentTerm newEntity(String tenantId, String code) {
        return new PaymentTerm(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.number("netDays", "Net days", true, "Invoice is due this many days after the invoice date").locked(),
                FieldSpec.number("discountDays", "Discount days", false, "Optional: pay within this many days ...").locked(),
                FieldSpec.decimal("discountPercent", "Discount %", false, "... to get this discount, e.g. 2").locked());
    }

    @Override
    protected void applyFields(PaymentTerm e, Requests.PaymentTermRequest r) {
        if ((r.discountDays() == null) != (r.discountPercent() == null)) {
            throw new ApiException.BusinessRule("INCOMPLETE_DISCOUNT", "Give both discountDays and discountPercent, or neither");
        }
        if (r.discountDays() != null && r.discountDays() > r.netDays()) {
            throw new ApiException.BusinessRule("DISCOUNT_AFTER_DUE_DATE", "discountDays cannot be greater than netDays");
        }
        e.update(r.netDays(), r.discountDays(), r.discountPercent() == null ? null : r.discountPercent().setScale(4, RoundingMode.UNNECESSARY));
    }

    @Override
    protected void describe(PaymentTerm e, Map<String, Object> v) {
        v.put("netDays", e.getNetDays());
        v.put("discountDays", e.getDiscountDays());
        v.put("discountPercent", e.getDiscountPercent() == null ? null : e.getDiscountPercent().stripTrailingZeros().toPlainString());
    }
}
