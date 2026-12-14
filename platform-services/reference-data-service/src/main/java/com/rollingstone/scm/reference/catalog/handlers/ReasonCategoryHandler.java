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

/** Groups of reason codes. */
@Component
public class ReasonCategoryHandler extends CodedHandler<ReasonCategory, Requests.ReasonCategoryRequest> {

    private final ReasonCategory.Repository repository;
    private final ReasonCode.Repository codes;

    public ReasonCategoryHandler(Lookups lookups, ReasonCategory.Repository repository, ReasonCode.Repository codes) {
        super(lookups);
        this.repository = repository;
        this.codes = codes;
    }

    @Override
    public RefType type() {
        return RefType.REASON_CATEGORY;
    }

    @Override
    public Class<Requests.ReasonCategoryRequest> requestType() {
        return Requests.ReasonCategoryRequest.class;
    }

    @Override
    public ReasonCategory.Repository repository() {
        return repository;
    }

    @Override
    protected ReasonCategory newEntity(String tenantId, String code) {
        return new ReasonCategory(tenantId, code);
    }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of();
    }

    @Override
    protected void applyFields(ReasonCategory e, Requests.ReasonCategoryRequest r) {
    }

    @Override
    protected void describe(ReasonCategory e, Map<String, Object> v) {
    }

    @Override
    public long activeDependents(ReasonCategory e) {
        return codes.countByTenantIdAndCategoryIdAndLifecycleStatus(e.getTenantId(), e.getId(), GovernedEntity.Lifecycle.ACTIVE);
    }
}
