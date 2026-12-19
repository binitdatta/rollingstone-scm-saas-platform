package com.rollingstone.scm.inbound.catalog.handlers;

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

import com.rollingstone.scm.inbound.catalog.FieldSpec;
import com.rollingstone.scm.inbound.catalog.MasterType;
import com.rollingstone.scm.inbound.catalog.Requests.InboundOrderTypeRequest;
import com.rollingstone.scm.inbound.catalog.TypeHandler;
import com.rollingstone.scm.inbound.common.error.ApiException;
import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;
import com.rollingstone.scm.inbound.model.InboundOrderType;
import com.rollingstone.scm.inbound.receiving.InboundOrder;

/**
 * Inbound order types: whether receipts need an ASN and whether accepted stock gets putaway tasks. A change applies to
 * receipts confirmed afterwards. A type with open inbound orders (OPEN or RECEIVING) cannot be deactivated (IN_USE).
 */
@Component
public class InboundOrderTypeHandler extends TypeHandler<InboundOrderType, InboundOrderTypeRequest> {

    /** Orders that still use their type's rules. */
    static final EnumSet<InboundOrder.Status> OPEN = EnumSet.of(InboundOrder.Status.OPEN, InboundOrder.Status.RECEIVING);

    private final InboundOrderType.Repository repository;
    private final InboundOrder.Repository orders;

    public InboundOrderTypeHandler(InboundOrderType.Repository repository, InboundOrder.Repository orders) {
        this.repository = repository;
        this.orders = orders;
    }

    @Override public MasterType type() { return MasterType.INBOUND_ORDER_TYPE; }
    @Override public Class<InboundOrderTypeRequest> requestType() { return InboundOrderTypeRequest.class; }
    @Override public GovernedRepository<InboundOrderType> repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("code", "Type code", true, "e.g. STANDARD, ASN_REQUIRED. Cannot change later.").fixed(),
                FieldSpec.text("name", "Name", true, null),
                FieldSpec.bool("requiresAsn", "Requires an ASN", "Inbound orders of this type are built from an ASN only, not straight from a purchase order"),
                FieldSpec.bool("putawayRequired", "Putaway tasks", "Accepted stock gets putaway tasks from the receiving location to storage"));
    }

    @Override
    public InboundOrderType create(String tenantId, InboundOrderTypeRequest r) {
        String code = r.code().trim().toUpperCase(Locale.ROOT);
        if (repository.existsByTenantIdAndCode(tenantId, code)) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", "InboundOrderType '" + code + "' already exists");
        }
        InboundOrderType t = new InboundOrderType(tenantId, code);
        apply(t, r);
        return t;
    }

    @Override
    public void apply(InboundOrderType t, InboundOrderTypeRequest r) {
        if (r.code() != null && !r.code().trim().toUpperCase(Locale.ROOT).equals(t.getCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a InboundOrderType can never change");
        }
        t.setName(r.name().trim());
        t.setRequiresAsn(r.requiresAsn());
        t.setPutawayRequired(r.putawayRequired());
    }

    @Override
    protected void describe(InboundOrderType t, Map<String, Object> v) {
        v.put("code", t.getCode());
        v.put("name", t.getName());
        v.put("requiresAsn", t.isRequiresAsn());
        v.put("putawayRequired", t.isPutawayRequired());
    }

    @Override
    public Optional<InboundOrderType> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository.findByTenantIdAndCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<InboundOrderType> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return repository.search(tenantId, status, like, PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("code")));
    }

    @Override public String key(InboundOrderType t) { return t.getCode(); }

    @Override
    public String summary(InboundOrderType t) {
        return t.getCode() + " - " + t.getName();
    }

    @Override
    public long activeDependents(InboundOrderType t) {
        return orders.countByTenantIdAndOrderTypeIdAndStatusIn(t.getTenantId(), t.getId(), OPEN);
    }
}
