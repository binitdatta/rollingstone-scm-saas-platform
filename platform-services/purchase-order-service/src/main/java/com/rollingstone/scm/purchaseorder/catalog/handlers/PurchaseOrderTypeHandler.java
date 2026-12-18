package com.rollingstone.scm.purchaseorder.catalog.handlers;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.purchaseorder.catalog.FieldSpec;
import com.rollingstone.scm.purchaseorder.catalog.MasterType;
import com.rollingstone.scm.purchaseorder.catalog.Requests.PurchaseOrderTypeRequest;
import com.rollingstone.scm.purchaseorder.catalog.TypeHandler;
import com.rollingstone.scm.purchaseorder.common.error.ApiException;
import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;
import com.rollingstone.scm.purchaseorder.model.PurchaseOrderType;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder;

/**
 * Purchase order types. Changing a type does not change orders already created: their lines keep the tolerances
 * they were created with, and an order's approval stages are fixed when it is submitted. A type with open orders
 * (not closed or cancelled) cannot be deactivated (IN_USE).
 */
@Component
public class PurchaseOrderTypeHandler extends TypeHandler<PurchaseOrderType, PurchaseOrderTypeRequest> {

    /** Orders that still use their type's rules. */
    static final EnumSet<PurchaseOrder.Status> OPEN = EnumSet.complementOf(EnumSet.of(PurchaseOrder.Status.CLOSED, PurchaseOrder.Status.CANCELLED));

    private final PurchaseOrderType.Repository repository;
    private final PurchaseOrder.Repository orders;

    public PurchaseOrderTypeHandler(PurchaseOrderType.Repository repository, PurchaseOrder.Repository orders) {
        this.repository = repository;
        this.orders = orders;
    }

    @Override public MasterType type() { return MasterType.PURCHASE_ORDER_TYPE; }
    @Override public Class<PurchaseOrderTypeRequest> requestType() { return PurchaseOrderTypeRequest.class; }
    @Override public GovernedRepository<PurchaseOrderType> repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("code", "Type code", true, "e.g. STANDARD, SPOT. Cannot change later.").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.bool("requiresApproval", "Requires approval", "Submitted orders wait for an approver who is neither the buyer nor the submitter"),
                FieldSpec.decimal("approvalThreshold", "Second approval above", false,
                        "Grand total above which a procurement manager must approve as well (empty = never)"),
                FieldSpec.bool("allowOverReceipt", "Accept over-receipts", "Beyond the tolerance: accept and open an OVERAGE discrepancy (else refuse)"),
                FieldSpec.decimal("overReceiptPct", "Over-receipt tolerance %", true, "How much more than ordered may arrive without a discrepancy"),
                FieldSpec.decimal("underReceiptPct", "Under-receipt tolerance %", true, "How much less may arrive and the line still close as received"));
    }

    @Override
    public PurchaseOrderType create(String tenantId, PurchaseOrderTypeRequest r) {
        String code = r.code().trim().toUpperCase(Locale.ROOT);
        if (repository.existsByTenantIdAndCode(tenantId, code)) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "PurchaseOrderType '" + code + "' already exists");
        }
        PurchaseOrderType t = new PurchaseOrderType(tenantId, code);
        apply(t, r);
        return t;
    }

    @Override
    public void apply(PurchaseOrderType t, PurchaseOrderTypeRequest r) {
        if (r.code() != null && !r.code().trim().toUpperCase(Locale.ROOT).equals(t.getCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a PurchaseOrderType can never change");
        }
        if (r.approvalThreshold() != null && !Boolean.TRUE.equals(r.requiresApproval())) {
            throw new ApiException.BusinessRule("THRESHOLD_WITHOUT_APPROVAL",
                    "approvalThreshold: a second approval needs a first one; set requiresApproval or leave the threshold empty");
        }
        t.setName(r.name().trim());
        t.setRequiresApproval(r.requiresApproval());
        t.setApprovalThreshold(r.approvalThreshold());
        t.setAllowOverReceipt(r.allowOverReceipt());
        t.setOverReceiptPct(r.overReceiptPct());
        t.setUnderReceiptPct(r.underReceiptPct());
    }

    @Override
    protected void describe(PurchaseOrderType t, Map<String, Object> v) {
        v.put("code", t.getCode());
        v.put("name", t.getName());
        v.put("requiresApproval", t.isRequiresApproval());
        v.put("approvalThreshold", plain(t.getApprovalThreshold()));
        v.put("allowOverReceipt", t.isAllowOverReceipt());
        v.put("overReceiptPct", plain(t.getOverReceiptPct()));
        v.put("underReceiptPct", plain(t.getUnderReceiptPct()));
    }

    private static BigDecimal plain(BigDecimal d) {
        return d == null ? null : d.stripTrailingZeros().scale() < 0 ? d.setScale(0) : d.stripTrailingZeros();
    }

    @Override
    public Optional<PurchaseOrderType> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<PurchaseOrderType> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, status, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("code")));
    }

    @Override public String key(PurchaseOrderType t) { return t.getCode(); }

    @Override
    public String summary(PurchaseOrderType t) {
        return t.getCode() + " - " + t.getName();
    }

    @Override
    public long activeDependents(PurchaseOrderType t) {
        return orders.countByTenantIdAndOrderTypeIdAndStatusIn(t.getTenantId(), t.getId(), OPEN);
    }
}
