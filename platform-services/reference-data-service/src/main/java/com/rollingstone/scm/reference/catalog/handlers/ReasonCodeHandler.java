package com.rollingstone.scm.reference.catalog.handlers;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import com.rollingstone.scm.reference.catalog.CodedHandler;
import com.rollingstone.scm.reference.catalog.FieldSpec;
import com.rollingstone.scm.reference.catalog.Lookups;
import com.rollingstone.scm.reference.catalog.RefType;
import com.rollingstone.scm.reference.catalog.Requests;
import com.rollingstone.scm.reference.model.GovernedEntity;
import com.rollingstone.scm.reference.model.ReasonCategory;
import com.rollingstone.scm.reference.model.ReasonCode;

/** Reason codes used by inventory, returns, quality and order services. */
@Component
public class ReasonCodeHandler extends CodedHandler<ReasonCode, Requests.ReasonCodeRequest> {

    private final ReasonCode.Repository repository;
    private final ReasonCategory.Repository categories;

    public ReasonCodeHandler(Lookups lookups, ReasonCode.Repository repository, ReasonCategory.Repository categories) {
        super(lookups);
        this.repository = repository;
        this.categories = categories;
    }

    @Override
    public RefType type() {
        return RefType.REASON_CODE;
    }

    @Override
    public Class<Requests.ReasonCodeRequest> requestType() {
        return Requests.ReasonCodeRequest.class;
    }

    @Override
    public ReasonCode.Repository repository() {
        return repository;
    }

    @Override
    protected ReasonCode newEntity(String tenantId, String code) {
        return new ReasonCode(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.ref("categoryCode", "Category", RefType.REASON_CATEGORY, null),
                FieldSpec.bool("approvalRequired", "Supervisor approval required where used", "e.g. writing off lost stock"));
    }

    @Override
    protected void applyFields(ReasonCode e, Requests.ReasonCodeRequest r) {
        ReasonCategory category = lookups.require(categories, e.getTenantId(), r.categoryCode(), RefType.REASON_CATEGORY, "categoryCode");
        e.update(category.getId(), Boolean.TRUE.equals(r.approvalRequired()));
    }

    @Override
    protected void describe(ReasonCode e, Map<String, Object> v) {
        v.put("categoryCode", lookups.code(categories, e.getCategoryId()));
        v.put("approvalRequired", e.isApprovalRequired());
    }

    @Override
    public List<GovernedEntity> parents(ReasonCode e) {
        return List.of(categories.findById(e.getCategoryId()).orElseThrow());
    }
}
