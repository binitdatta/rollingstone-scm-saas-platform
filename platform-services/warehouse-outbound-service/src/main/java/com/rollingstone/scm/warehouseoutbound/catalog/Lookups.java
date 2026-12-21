package com.rollingstone.scm.warehouseoutbound.catalog;

import java.util.Locale;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.model.CodedEntity;
import com.rollingstone.scm.warehouseoutbound.model.CodedRepository;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;

/** Resolves references between master data records: by code on the way in, back to code on the way out. */
@Component
public class Lookups {

    /**
     * The record with this code in the tenant, for use as a parent. Unknown codes and ARCHIVED records are rejected
     * (422): a new reference to something that is gone for good would be a data quality defect from day one.
     */
    public <E extends CodedEntity> E require(CodedRepository<E> repository, String tenantId, String code, MasterType type, String field) {
        String normalized = code == null ? null : code.trim().toUpperCase(Locale.ROOT);
        E e = normalized == null ? null : repository.findByTenantIdAndCode(tenantId, normalized).orElse(null);
        if (e == null) {
            throw new ApiException.BusinessRule("UNKNOWN_REFERENCE",
                    field + ": there is no " + type.label().toLowerCase(Locale.ROOT) + " with code '" + code + "' in this tenant");
        }
        if (e.getLifecycleStatus() == GovernedEntity.Lifecycle.ARCHIVED) {
            throw new ApiException.BusinessRule("REFERENCE_ARCHIVED", field + ": " + type.aggregate() + " '" + e.getCode() + "' is archived");
        }
        return e;
    }

    public String code(CodedRepository<? extends CodedEntity> repository, Long id) {
        return id == null ? null : repository.findById(id).map(CodedEntity::getCode).orElse("#" + id);
    }
}
