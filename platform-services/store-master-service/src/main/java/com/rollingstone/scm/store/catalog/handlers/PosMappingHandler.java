package com.rollingstone.scm.store.catalog.handlers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.store.catalog.CodedHandler;
import com.rollingstone.scm.store.catalog.DetailHandler;
import com.rollingstone.scm.store.catalog.FieldSpec;
import com.rollingstone.scm.store.catalog.Lookups;
import com.rollingstone.scm.store.catalog.MasterType;
import com.rollingstone.scm.store.catalog.Requests;
import com.rollingstone.scm.store.catalog.TypeHandler;
import com.rollingstone.scm.store.common.error.ApiException;
import com.rollingstone.scm.store.model.*;
import com.rollingstone.scm.store.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.store.remote.OwnerServices;
import com.rollingstone.scm.store.remote.OwnerServices.Ref;

/**
 * The number a point-of-sale (or other) system uses for a store: sales arrive as "POS 0001" and must land on S-CHI-001.
 * One code per system per store, and a code means one store in its system.
 */
@Component
public class PosMappingHandler extends DetailHandler<StorePosMapping, Requests.PosMappingRequest> {

    private final StorePosMapping.Repository repository;
    private final StoreRefs refs;

    public PosMappingHandler(Lookups lookups, StorePosMapping.Repository repository, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.POS_MAPPING; }
    @Override public Class<Requests.PosMappingRequest> requestType() { return Requests.PosMappingRequest.class; }
    @Override public StorePosMapping.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.text("sourceSystem", "System", true, "e.g. POS, LOYALTY, ECOM").fixed(),
                FieldSpec.text("externalStoreCode", "Code in that system", true, "e.g. 0001").locked());
    }

    @Override
    public StorePosMapping create(String tenantId, Requests.PosMappingRequest r) {
        RetailStore store = refs.store(tenantId, r.storeCode());
        String system = r.sourceSystem().trim();
        repository.findByTenantIdAndStoreIdAndSourceSystem(tenantId, store.getId(), system).ifPresent(o -> {
            throw new ApiException.Conflict("POS_SYSTEM_EXISTS", "Store " + store.getStoreCode() + " already has code " + o.getExternalStoreCode()
                    + " in " + system + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
        });
        StorePosMapping m = new StorePosMapping(tenantId);
        m.setStoreId(store.getId());
        m.setSourceSystem(system);
        fill(m, r);
        return m;
    }

    @Override
    public void apply(StorePosMapping m, Requests.PosMappingRequest r) {
        if (!r.sourceSystem().trim().equals(m.getSourceSystem())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [sourceSystem]");
        }
        fill(m, r);
    }

    private void fill(StorePosMapping m, Requests.PosMappingRequest r) {
        String code = r.externalStoreCode().trim();
        repository.findByTenantIdAndSourceSystemAndExternalStoreCode(m.getTenantId(), m.getSourceSystem(), code)
                .filter(o -> !o.getId().equals(m.getId())).ifPresent(o -> {
                    throw new ApiException.Conflict("POS_CODE_TAKEN", m.getSourceSystem() + " code " + code + " already means store "
                            + refs.storeCode(o.getStoreId()) + " (#" + o.getId() + ", " + o.getLifecycleStatus() + ")");
                });
        m.setExternalStoreCode(code);
    }

    @Override
    protected void describe(StorePosMapping m, Map<String, Object> v) {
        v.put("storeCode", refs.storeCode(m.getStoreId()));
        v.put("sourceSystem", m.getSourceSystem());
        v.put("externalStoreCode", m.getExternalStoreCode());
    }

    @Override
    public List<GovernedEntity> parents(StorePosMapping m) {
        return List.of(refs.storeById(m.getStoreId()));
    }

    @Override
    public String summary(StorePosMapping m) {
        return m.getSourceSystem() + " " + m.getExternalStoreCode() + " = " + refs.storeCode(m.getStoreId());
    }
}
