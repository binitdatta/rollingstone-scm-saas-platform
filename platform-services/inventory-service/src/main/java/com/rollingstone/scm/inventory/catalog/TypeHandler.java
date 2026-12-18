package com.rollingstone.scm.inventory.catalog;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import com.rollingstone.scm.inventory.model.CodedEntity;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;

/**
 * Everything type-specific about one master data type: its request body, its fields, how a request becomes an entity,
 * its parents (must be ACTIVE before it can be) and its dependents (block deactivation). The life cycle, four-eyes
 * rule, history and events are the same for every type and live in MasterDataService.
 *
 * @param <E> entity
 * @param <R> request body
 */
public abstract class TypeHandler<E extends GovernedEntity, R> {

    /** View keys that are not business content (excluded from change diffs). */
    public static final Set<String> META = Set.of("id", "type", "key", "status", "version", "createdAt", "createdBy",
            "updatedAt", "updatedBy");

    public abstract MasterType type();

    public abstract Class<R> requestType();

    public abstract GovernedRepository<E> repository();

    /** All fields a client may send, in form order. */
    public abstract List<FieldSpec> fields();

    /** New entity from a validated create request: references resolved, uniqueness and cross-field rules checked. */
    public abstract E create(String tenantId, R request);

    /** Applies an update request to an existing entity (same checks as create). */
    public abstract void apply(E entity, R request);

    /** Adds the type-specific fields to a view, using the request's field names. */
    protected abstract void describe(E entity, Map<String, Object> view);

    public abstract Optional<E> find(String tenantId, String key);

    public abstract Page<E> search(String tenantId, GovernedEntity.Lifecycle status, String q, Pageable pageable);

    /** How clients address the record: its code, or its id for types without a code. */
    public abstract String key(E entity);

    /**
     * What a tenant user needs to create, edit, deactivate or archive records of this type: SETUP_EDIT for owners and
     * stock statuses (governed), HANDLE_STOCK for lots and handling units (recorded on the warehouse floor).
     */
    public com.rollingstone.scm.inventory.common.security.Permission editPermission() {
        return com.rollingstone.scm.inventory.common.security.Permission.SETUP_EDIT;
    }

    /** New records start as DRAFT and need an approver, unless the type says otherwise. */
    public GovernedEntity.Lifecycle initialStatus() {
        return GovernedEntity.Lifecycle.DRAFT;
    }

    /** False for records that are facts once recorded (credit reviews, consents): correct them by deactivating and re-entering. */
    public boolean updatable() {
        return true;
    }

    /** Records that must be ACTIVE before this one may become ACTIVE. */
    public List<GovernedEntity> parents(E entity) {
        return List.of();
    }

    /**
     * Completeness check before the record becomes ACTIVE (approve, reactivate), beyond its parents: e.g. a pick path
     * needs at least two steps. Throws a 422 naming what is missing.
     */
    public void readyToActivate(E entity) {
    }

    /**
     * After APPROVE or REACTIVATE moved the record to ACTIVE, in the same transaction: the governed decision some
     * records carry (an approved label revision supersedes the one that printed before).
     */
    public void onActivated(E entity, String who, Instant now, String comment, boolean reactivation) {
    }

    /** After REJECT (the record stays a DRAFT): e.g. a status the record carries for others. */
    public void onRejected(E entity, String who, Instant now, String comment) {
    }

    /** After DEACTIVATE: e.g. something that depended on the record being ACTIVE. */
    public void onDeactivated(E entity, String who, Instant now) {
    }

    /** Refuses a deactivation for a reason of the type itself; runs before the IN_USE check so the specific reason wins. */
    public void beforeDeactivate(E entity) {
    }

    /**
     * Fields written to history and events as "[redacted]": personal data (e-mail, phone) and references to
     * secrets or payment tokens. The API still returns them to callers allowed to read the record.
     */
    public Set<String> redactedFields() {
        return Set.of();
    }

    /** ACTIVE records that use this one; deactivation is refused while there are any. */
    public long activeDependents(E entity) {
        return 0;
    }

    /** Hook after the first save, e.g. a calendar gets its default working week. */
    public void afterCreate(E entity, String who, Instant now) {
    }

    /** One line for lists and messages. */
    public String summary(E entity) {
        return entity instanceof CodedEntity c ? c.getCode() + " - " + c.getName() : type().aggregate() + " #" + entity.getId();
    }

    public Set<String> lockedWhenActive() {
        return fields().stream().filter(FieldSpec::lockedWhenActive).map(FieldSpec::name).collect(Collectors.toSet());
    }

    public Set<String> immutableFields() {
        return fields().stream().filter(FieldSpec::immutable).map(FieldSpec::name).collect(Collectors.toSet());
    }

    public Map<String, Object> view(E e) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", e.getId());
        v.put("type", type().name());
        v.put("key", key(e));
        if (e instanceof CodedEntity c) {
            v.put("code", c.getCode());
            v.put("name", c.getName());
            v.put("description", c.getDescription());
        }
        describe(e, v);
        v.put("status", e.getLifecycleStatus().name());
        v.put("version", e.version());
        v.put("createdAt", e.getCreatedAt());
        v.put("createdBy", e.getCreatedBy());
        v.put("updatedAt", e.getUpdatedAt());
        v.put("updatedBy", e.getUpdatedBy());
        return v;
    }
}
