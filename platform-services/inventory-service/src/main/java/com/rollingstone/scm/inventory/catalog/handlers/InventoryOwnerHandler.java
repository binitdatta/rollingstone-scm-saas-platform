package com.rollingstone.scm.inventory.catalog.handlers;

import java.math.BigDecimal;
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
import com.rollingstone.scm.inventory.catalog.Requests.OwnerRequest;
import com.rollingstone.scm.inventory.catalog.TypeHandler;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;
import com.rollingstone.scm.inventory.model.InventoryOwner;
import com.rollingstone.scm.inventory.remote.RemoteServices;
import com.rollingstone.scm.inventory.remote.RemoteServices.Ref;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Inventory owners. The legal entity is checked with enterprise-service and may own stock under one owner code only.
 * Governed: created as DRAFT, approved by a second person; an owner with stock cannot be deactivated.
 */
@Component
public class InventoryOwnerHandler extends TypeHandler<InventoryOwner, OwnerRequest> {

    static final List<String> STATUSES = List.of(InventoryOwner.OPEN, InventoryOwner.BLOCKED);

    private final InventoryOwner.Repository repository;
    private final StockBalance.Repository balances;
    private final RemoteServices remote;

    public InventoryOwnerHandler(InventoryOwner.Repository repository, StockBalance.Repository balances, RemoteServices remote) {
        this.repository = repository;
        this.balances = balances;
        this.remote = remote;
    }

    @Override public MasterType type() { return MasterType.INVENTORY_OWNER; }
    @Override public Class<OwnerRequest> requestType() { return OwnerRequest.class; }
    @Override public GovernedRepository<InventoryOwner> repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("ownerCode", "Owner code", true, "How inventory names this owner, e.g. ACME-US. Cannot change later.").fixed(),
                FieldSpec.text("legalEntityCode", "Legal entity", true, "The enterprise legal entity that legally owns the stock, e.g. ACME-US").locked(),
                FieldSpec.options("ownerStatus", "Receipts", STATUSES, "OPEN accepts receipts; BLOCKED keeps the stock but takes no new receipts"));
    }

    @Override
    public InventoryOwner create(String tenantId, OwnerRequest r) {
        String code = InventoryRefs.norm(r.ownerCode());
        if (repository.existsByTenantIdAndOwnerCode(tenantId, code)) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "InventoryOwner '" + code + "' already exists");
        }
        InventoryOwner o = new InventoryOwner(tenantId, code);
        apply(o, r);
        return o;
    }

    @Override
    public void apply(InventoryOwner o, OwnerRequest r) {
        if (r.ownerCode() != null && !InventoryRefs.norm(r.ownerCode()).equals(o.getOwnerCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of an InventoryOwner can never change");
        }
        String status = InventoryRefs.norm(r.ownerStatus());
        if (!STATUSES.contains(status)) {
            throw new ApiException.BusinessRule("INVALID_OWNER_STATUS", "ownerStatus must be one of " + STATUSES);
        }
        String legal = InventoryRefs.norm(r.legalEntityCode());
        if (!legal.equals(o.getOwnerRef())) {
            repository.findByTenantIdAndOwnerRef(o.getTenantId(), legal).filter(x -> !x.getOwnerCode().equals(o.getOwnerCode()))
                    .ifPresent(x -> {
                        throw new ApiException.Conflict("DUPLICATE_LEGAL_ENTITY", "legalEntityCode '" + legal + "' already owns stock as owner '"
                                + x.getOwnerCode() + "'");
                    });
            remote.requireActive(o.getTenantId(), List.of(Ref.legalEntity(legal, "legalEntityCode")));
            o.setOwnerRef(legal);
        }
        o.setStatus(status);
    }

    @Override
    protected void describe(InventoryOwner o, Map<String, Object> v) {
        v.put("ownerCode", o.getOwnerCode());
        v.put("legalEntityCode", o.getOwnerRef());
        v.put("ownerStatus", o.getStatus());
    }

    @Override
    public Optional<InventoryOwner> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndOwnerCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<InventoryOwner> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, status, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("ownerCode")));
    }

    @Override public String key(InventoryOwner o) { return o.getOwnerCode(); }

    @Override
    public String summary(InventoryOwner o) {
        return o.getOwnerCode() + " - legal entity " + o.getOwnerRef() + (InventoryOwner.BLOCKED.equals(o.getStatus()) ? " (receipts blocked)" : "");
    }

    @Override
    public long activeDependents(InventoryOwner o) {
        return balances.countByTenantIdAndOwnerIdAndOnHandGreaterThan(o.getTenantId(), o.getId(), BigDecimal.ZERO);
    }
}
