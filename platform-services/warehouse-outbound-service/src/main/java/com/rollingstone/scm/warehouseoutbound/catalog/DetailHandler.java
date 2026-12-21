package com.rollingstone.scm.warehouseoutbound.catalog;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;

/**
 * Base for types without a code (addresses, opening hours, memberships ...): addressed by numeric id, listed in id
 * order. The record they belong to is chosen at create and can never change: to move it, archive and re-create.
 */
public abstract class DetailHandler<E extends GovernedEntity, R> extends TypeHandler<E, R> {

    protected final Lookups lookups;

    protected DetailHandler(Lookups lookups) {
        this.lookups = lookups;
    }

    @Override
    public Optional<E> find(String tenantId, String key) {
        return parseId(key).flatMap(id -> repository().findByTenantIdAndId(tenantId, id));
    }

    @Override
    public Page<E> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable) {
        Pageable sorted = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("id"));
        return status == null ? repository().findByTenantId(tenantId, sorted)
                : repository().findByTenantIdAndLifecycleStatus(tenantId, status, sorted);
    }

    @Override
    public String key(E e) {
        return String.valueOf(e.getId());
    }

    protected static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    public static Optional<Long> parseId(String key) {
        try {
            return Optional.of(Long.parseLong(key));
        } catch (NumberFormatException | NullPointerException e) {
            return Optional.empty();
        }
    }
}
