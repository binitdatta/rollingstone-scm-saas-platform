package com.rollingstone.scm.enterprise.catalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import com.rollingstone.scm.enterprise.common.error.ApiException;
import com.rollingstone.scm.enterprise.model.CodedEntity;
import com.rollingstone.scm.enterprise.model.CodedRepository;
import com.rollingstone.scm.enterprise.model.GovernedEntity;

/** Base for types identified by a code: code / name / description handling, lookup by code, search. */
public abstract class CodedHandler<E extends CodedEntity, R extends Requests.Coded> extends TypeHandler<E, R> {

    protected final Lookups lookups;

    protected CodedHandler(Lookups lookups) {
        this.lookups = lookups;
    }

    @Override
    public abstract CodedRepository<E> repository();

    /** A new, empty entity with its code. */
    protected abstract E newEntity(String tenantId, String code);

    /** Copies and checks the type-specific fields (shared by create and update). */
    protected abstract void applyFields(E entity, R request);

    /** The type-specific fields, after code, name and description. */
    protected abstract List<FieldSpec> typeFields();

    @Override
    public List<FieldSpec> fields() {
        List<FieldSpec> f = new ArrayList<>();
        f.add(FieldSpec.text("code", "Code", true, "Upper-case letters, digits, '.', '_' or '-'. Cannot change later.").fixed());
        f.add(FieldSpec.text("name", "Name", true, null));
        f.add(FieldSpec.text("description", "Description", false, null));
        f.addAll(typeFields());
        return f;
    }

    @Override
    public E create(String tenantId, R request) {
        if (request.code() == null || request.code().isBlank()) {
            throw new ApiException.BadRequest("CODE_REQUIRED", "code is required when creating a " + type().aggregate());
        }
        if (repository().existsByTenantIdAndCode(tenantId, request.code())) {
            throw new ApiException.Conflict("CODE_ALREADY_EXISTS", type().aggregate() + " '" + request.code() + "' already exists");
        }
        E e = newEntity(tenantId, request.code());
        e.describe(request.name().trim(), blankToNull(request.description()));
        applyFields(e, request);
        return e;
    }

    @Override
    public void apply(E e, R request) {
        if (request.code() != null && !request.code().equals(e.getCode())) {
            throw new ApiException.BusinessRule("CODE_IMMUTABLE", "The code of a " + type().aggregate() + " can never change");
        }
        e.describe(request.name().trim(), blankToNull(request.description()));
        applyFields(e, request);
    }

    @Override
    public Optional<E> find(String tenantId, String key) {
        return key == null ? Optional.empty() : repository().findByTenantIdAndCode(tenantId, key.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public Page<E> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        Pageable sorted = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("code"));
        return repository().search(tenantId, status, like, sorted);
    }

    @Override
    public String key(E e) {
        return e.getCode();
    }

    protected static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** Uniqueness of an alternate key (ISO code, locale tag): 409 when another record of the tenant already has it. */
    protected void unique(Optional<E> holder, E self, String field, String value) {
        if (holder.isPresent() && (self.getId() == null || !holder.get().getId().equals(self.getId()))) {
            throw new ApiException.Conflict("DUPLICATE_" + field.replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT),
                    field + " '" + value + "' is already used by " + type().aggregate() + " '" + holder.get().getCode() + "'");
        }
    }
}
