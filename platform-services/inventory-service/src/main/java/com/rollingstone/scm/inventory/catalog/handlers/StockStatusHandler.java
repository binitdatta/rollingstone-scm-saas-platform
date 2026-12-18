package com.rollingstone.scm.inventory.catalog.handlers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.inventory.catalog.FieldSpec;
import com.rollingstone.scm.inventory.catalog.MasterType;
import com.rollingstone.scm.inventory.catalog.Requests.StockStatusRequest;
import com.rollingstone.scm.inventory.catalog.TypeHandler;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;
import com.rollingstone.scm.inventory.model.StockStatus;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Stock statuses. What a status means for allocation and availability is locked while it is ACTIVE: stock already
 * sits in it, and orders and ATP rely on it. AVAILABLE (the default for receipts) can never be deactivated, and a
 * status with stock in it neither.
 */
@Component
public class StockStatusHandler extends TypeHandler<StockStatus, StockStatusRequest> {

    private final StockStatus.Repository repository;
    private final StockBalance.Repository balances;

    public StockStatusHandler(StockStatus.Repository repository, StockBalance.Repository balances) {
        this.repository = repository;
        this.balances = balances;
    }

    @Override public MasterType type() { return MasterType.STOCK_STATUS; }
    @Override public Class<StockStatusRequest> requestType() { return StockStatusRequest.class; }
    @Override public GovernedRepository<StockStatus> repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("statusCode", "Status code", true, "e.g. AVAILABLE, QC_HOLD, DAMAGED. Cannot change later.").fixed(),
                FieldSpec.text("description", "Description", true, null),
                FieldSpec.bool("allocatable", "Allocatable", "Orders may reserve stock in this status").locked(),
                FieldSpec.bool("sellable", "Sellable", "Counts as sellable stock for availability (ATP)").locked());
    }

    @Override
    public StockStatus create(String tenantId, StockStatusRequest r) {
        String code = InventoryRefs.norm(r.statusCode());
        if (repository.existsByTenantIdAndStatusCode(tenantId, code)) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "StockStatus '" + code + "' already exists");
        }
        StockStatus s = new StockStatus(tenantId, code);
        apply(s, r);
        return s;
    }

    @Override
    public void apply(StockStatus s, StockStatusRequest r) {
        if (r.statusCode() != null && !InventoryRefs.norm(r.statusCode()).equals(s.getStatusCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a StockStatus can never change");
        }
        if (Boolean.TRUE.equals(r.sellable()) && !Boolean.TRUE.equals(r.allocatable())) {
            throw new ApiException.BusinessRule("SELLABLE_NOT_ALLOCATABLE", "A sellable status must also be allocatable: ATP would promise stock no order can reserve");
        }
        s.setDescription(r.description().trim());
        s.setAllocatable(r.allocatable());
        s.setSellable(r.sellable());
    }

    @Override
    protected void describe(StockStatus s, Map<String, Object> v) {
        v.put("statusCode", s.getStatusCode());
        v.put("description", s.getDescription());
        v.put("allocatable", s.isAllocatable());
        v.put("sellable", s.isSellable());
    }

    @Override
    public Optional<StockStatus> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndStatusCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<StockStatus> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, status, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("statusCode")));
    }

    @Override public String key(StockStatus s) { return s.getStatusCode(); }

    @Override
    public String summary(StockStatus s) {
        return s.getStatusCode() + " - " + s.getDescription();
    }

    @Override
    public long activeDependents(StockStatus s) {
        return balances.countByTenantIdAndStatusIdAndOnHandGreaterThan(s.getTenantId(), s.getId(), BigDecimal.ZERO);
    }

    @Override
    public void beforeDeactivate(StockStatus s) {
        if (StockStatus.AVAILABLE.equals(s.getStatusCode())) {
            throw new ApiException.BusinessRule("DEFAULT_STATUS", "AVAILABLE is the status every receipt gets by default; it cannot be deactivated");
        }
    }
}
