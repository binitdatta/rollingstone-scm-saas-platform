package com.rollingstone.scm.warehouseoutbound.change;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.warehouseoutbound.catalog.HandlerRegistry;
import com.rollingstone.scm.warehouseoutbound.catalog.MasterType;
import com.rollingstone.scm.warehouseoutbound.catalog.TypeHandler;
import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.common.json.JsonSupport;
import com.rollingstone.scm.warehouseoutbound.common.security.Actor;
import com.rollingstone.scm.warehouseoutbound.common.security.CurrentActor;
import com.rollingstone.scm.warehouseoutbound.common.web.ETags;
import com.rollingstone.scm.warehouseoutbound.common.web.PageResponse;
import com.rollingstone.scm.warehouseoutbound.common.web.Paging;
import com.rollingstone.scm.warehouseoutbound.idempotency.IdempotencyService;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantContext;

/**
 * The governed life cycle, identical for every master data type:
 * <pre>
 *   create (steward)  -> DRAFT  --approve (approver, not the last editor)--> ACTIVE
 *                        DRAFT  --reject (approver, comment required)-----> DRAFT (steward fixes it)
 *   ACTIVE --deactivate (steward, nothing ACTIVE uses it)--> INACTIVE --reactivate (approver, not the last editor)--> ACTIVE
 *   DRAFT or INACTIVE --archive (steward)--> ARCHIVED (final; the code stays taken)
 * </pre>
 * Editing an ACTIVE record changes descriptive fields immediately; fields other services rely on (ISO codes,
 * decimals, conversion factors ...) are locked while ACTIVE. Every change needs the version the caller saw
 * (If-Match), writes a business_audit row and an outbox event in the same transaction.
 */
@Service
public class MasterDataService {

    public enum Action { APPROVE, REJECT, DEACTIVATE, REACTIVATE, ARCHIVE }

    /** One entry of a record's history. */
    public record HistoryEntry(Long auditId, Instant at, String operation, String actor, String correlationId, JsonNode changes) {
    }

    /** Result of a create: the record and whether it was an idempotent replay. */
    public record Created(Map<String, Object> view, boolean replayed) {
    }

    private final HandlerRegistry handlers;
    private final TenantContext tenants;
    private final ChangeRecorder recorder;
    private final BusinessAudit.Repository audits;
    private final IdempotencyService idempotency;
    private final CurrentActor currentActor;
    private final JsonSupport json;
    private final Validator validator;
    private final EntityManager entityManager;
    private final Clock clock;

    public MasterDataService(HandlerRegistry handlers, TenantContext tenants, ChangeRecorder recorder, BusinessAudit.Repository audits,
                            IdempotencyService idempotency, CurrentActor currentActor, JsonSupport json, Validator validator,
                            EntityManager entityManager, Clock clock) {
        this.handlers = handlers;
        this.tenants = tenants;
        this.recorder = recorder;
        this.audits = audits;
        this.idempotency = idempotency;
        this.currentActor = currentActor;
        this.json = json;
        this.validator = validator;
        this.entityManager = entityManager;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ reads

    @Transactional(readOnly = true)
    public PageResponse<Map<String, Object>> list(MasterType type, String tenant, String status, String q, int page, int size) {
        TenantContext.Scope scope = tenants.read(tenant);
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        Page<GovernedEntity> result = h.search(scope.tenantId(), parseStatus(status), q, Paging.of(page, size, Sort.unsorted()));
        return PageResponse.of(result, h::view);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> get(MasterType type, String tenant, String key) {
        TenantContext.Scope scope = tenants.read(tenant);
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        return h.view(load(h, scope, key));
    }

    @Transactional(readOnly = true)
    public List<HistoryEntry> history(MasterType type, String tenant, String key) {
        TenantContext.Scope scope = tenants.read(tenant);
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        GovernedEntity e = load(h, scope, key);
        return audits.findByTenantIdAndEntityTypeAndEntityIdOrderByOccurredAtDescAuditIdDesc(scope.tenantId(), type.name(), e.getId())
                .stream().map(a -> new HistoryEntry(a.getAuditId(), a.getOccurredAt(), a.getOperation().name(), a.getActorSubject(),
                        a.getCorrelationId(), a.getChangedFields() == null ? null : json.read(a.getChangedFields())))
                .toList();
    }

    // ------------------------------------------------------------------ commands

    /** POST: creates the record (DRAFT for governed types). Idempotent per Idempotency-Key. */
    public Created create(MasterType type, String tenant, JsonNode body, String idempotencyKey) {
        TenantContext.Scope scope = tenants.write(tenant, handlers.get(type).editPermission());
        if (scope.template() && !type.templated()) {
            throw new ApiException.BusinessRule("NOT_A_TEMPLATE_TYPE", "The platform template holds sales channels only; a " + type.label().toLowerCase(java.util.Locale.ROOT) + " belongs to a tenant (send X-Tenant-Id as a tenant user)");
        }
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        Object request = convert(h, body);
        IdempotencyService.Outcome outcome = idempotency.execute(scope.tenantId(), "create:" + type.path(), idempotencyKey,
                body, 201, () -> createNow(h, scope, request));
        GovernedEntity created = h.repository().findByTenantIdAndId(scope.tenantId(), outcome.resourceId())
                .orElseThrow(() -> new ApiException.NotFound(type.aggregate(), outcome.resourceId()));
        return new Created(h.view(created), outcome.replayed());
    }

    /** Runs inside the idempotency transaction. */
    private Long createNow(TypeHandler<GovernedEntity, Object> h, TenantContext.Scope scope, Object request) {
        Actor actor = currentActor.get();
        Instant now = clock.instant();
        GovernedEntity e = h.create(scope.tenantId(), request);
        Lifecycle initial = h.initialStatus();
        e.initialize(initial, actor.auditName(), now);
        if (initial == Lifecycle.ACTIVE) {
            requireActiveParents(h, e);
        }
        h.repository().saveAndFlush(e);
        h.afterCreate(e, actor.auditName(), now);
        Map<String, Object> view = h.view(e);
        Map<String, Object> changes = new LinkedHashMap<>();
        view.forEach((k, v) -> {
            if (!TypeHandler.META.contains(k) && v != null) {
                changes.put(k, change(null, v));
            }
        });
        recorder.record(h.type(), e, h.key(e), BusinessAudit.Operation.CREATE, "Created", redact(h, changes), null, redact(h, view));
        return e.getId();
    }

    /** PUT: changes the record's content. Requires the version the caller saw. */
    @Transactional
    public Map<String, Object> update(MasterType type, String tenant, String key, Long expectedVersion, JsonNode body) {
        TenantContext.Scope scope = tenants.write(tenant, handlers.get(type).editPermission());
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        Object request = convert(h, body);
        GovernedEntity e = load(h, scope, key);
        if (e.getLifecycleStatus() == Lifecycle.ARCHIVED) {
            throw new ApiException.Conflict("RECORD_ARCHIVED", type.aggregate() + " '" + key + "' is archived and read-only");
        }
        if (!h.updatable()) {
            h.apply(e, request);   // the handler explains why (e.g. credit reviews and consents are facts)
        }
        ETags.check(type.aggregate(), ETags.requireVersionValue(expectedVersion), e.version());
        Map<String, Object> before = h.view(e);
        h.apply(e, request);
        Map<String, Object> after = h.view(e);
        Map<String, Object> changes = diff(before, after);
        if (changes.isEmpty()) {
            return before;
        }
        Set<String> immutable = intersect(changes.keySet(), h.immutableFields());
        if (!immutable.isEmpty()) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: " + immutable);
        }
        if (e.isActive()) {
            Set<String> locked = intersect(changes.keySet(), h.lockedWhenActive());
            if (!locked.isEmpty()) {
                throw new ApiException.BusinessRule("FIELD_LOCKED_WHEN_ACTIVE", "While the " + type.aggregate()
                        + " is ACTIVE these fields cannot change, because other services rely on them: " + locked
                        + ". Deactivate it and create a new one, or change it while it is still a DRAFT.");
            }
        }
        e.touch(currentActor.get().auditName(), clock.instant());
        h.repository().saveAndFlush(e);
        Map<String, Object> view = h.view(e);
        recorder.record(type, e, h.key(e), BusinessAudit.Operation.UPDATE, "Updated", redact(h, changes), null, redact(h, view));
        return view;
    }

    /** Life-cycle transition. Requires the version the caller saw: you approve exactly what you reviewed. */
    @Transactional
    public Map<String, Object> transition(MasterType type, String tenant, String key, Long expectedVersion, Action action, String comment) {
        TenantContext.Scope scope = switch (action) {
            case APPROVE, REJECT, REACTIVATE -> tenants.approve(tenant);
            case DEACTIVATE, ARCHIVE -> tenants.write(tenant, handlers.get(type).editPermission());
        };
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        GovernedEntity e = load(h, scope, key);
        ETags.check(type.aggregate(), ETags.requireVersionValue(expectedVersion), e.version());
        Lifecycle from = e.getLifecycleStatus();
        Map<String, Object> beforeView = h.view(e);
        String cleanComment = comment == null || comment.isBlank() ? null : comment.trim();
        Instant now = clock.instant();
        BusinessAudit.Operation operation;
        String event;
        switch (action) {
            case APPROVE -> {
                expect(e, type, action, Lifecycle.DRAFT);
                fourEyes(e, type);
                requireActiveParents(h, e);
                h.readyToActivate(e);
                e.changeStatus(Lifecycle.ACTIVE, now);
                h.onActivated(e, currentActor.get().auditName(), now, cleanComment, false);
                operation = BusinessAudit.Operation.APPROVE;
                event = "Approved";
            }
            case REJECT -> {
                expect(e, type, action, Lifecycle.DRAFT);
                if (cleanComment == null) {
                    throw new ApiException.BusinessRule("COMMENT_REQUIRED", "Say why the draft is rejected, so the steward can fix it");
                }
                fourEyes(e, type);
                // Content and status stay as they are; the version still moves so the rejection is a distinct event.
                // PESSIMISTIC (not OPTIMISTIC) force increment: the version moves now, so the response ETag and the event carry it.
                entityManager.lock(e, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
                h.onRejected(e, currentActor.get().auditName(), now, cleanComment);
                operation = BusinessAudit.Operation.REJECT;
                event = "Rejected";
            }
            case DEACTIVATE -> {
                expect(e, type, action, Lifecycle.ACTIVE);
                h.beforeDeactivate(e);
                long users = h.activeDependents(e);
                if (users > 0) {
                    throw new ApiException.Conflict("IN_USE", type.aggregate() + " '" + key + "' is used by " + users
                            + " ACTIVE record(s); deactivate those first");
                }
                e.changeStatus(Lifecycle.INACTIVE, now);
                h.onDeactivated(e, currentActor.get().auditName(), now);
                operation = BusinessAudit.Operation.DEACTIVATE;
                event = "Deactivated";
            }
            case REACTIVATE -> {
                expect(e, type, action, Lifecycle.INACTIVE);
                fourEyes(e, type);
                requireActiveParents(h, e);
                h.readyToActivate(e);
                e.changeStatus(Lifecycle.ACTIVE, now);
                h.onActivated(e, currentActor.get().auditName(), now, cleanComment, true);
                operation = BusinessAudit.Operation.APPROVE;
                event = "Reactivated";
            }
            case ARCHIVE -> {
                if (from != Lifecycle.DRAFT && from != Lifecycle.INACTIVE) {
                    throw invalid(type, key, action, from, "DRAFT or INACTIVE");
                }
                e.changeStatus(Lifecycle.ARCHIVED, now);
                operation = BusinessAudit.Operation.DELETE;
                event = "Archived";
            }
            default -> throw new IllegalStateException(action.name());
        }
        h.repository().saveAndFlush(e);
        entityManager.flush();
        Map<String, Object> changes = new LinkedHashMap<>();
        if (from != e.getLifecycleStatus()) {
            changes.put("status", change(from.name(), e.getLifecycleStatus().name()));
        }
        Map<String, Object> view = h.view(e);
        changes.putAll(diff(beforeView, view));   // what a decision hook changed (verification, qualification, contract status)
        recorder.record(type, e, h.key(e), operation, event, redact(h, changes), cleanComment, redact(h, view));
        return view;
    }

    // ------------------------------------------------------------------ helpers shared with other services

    public GovernedEntity load(TypeHandler<GovernedEntity, Object> h, TenantContext.Scope scope, String key) {
        return h.find(scope.tenantId(), key).orElseThrow(() -> new ApiException.NotFound(h.type().aggregate(), key));
    }

    /** JSON body -> the type's request record, with bean validation (400 VALIDATION_FAILED with violations). */
    public Object convert(TypeHandler<GovernedEntity, Object> h, JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new ApiException.BadRequest("MALFORMED_REQUEST", "The request body must be a JSON object");
        }
        Object request;
        try {
            request = json.mapper().treeToValue(body, h.requestType());
        } catch (JacksonException | IllegalArgumentException e) {
            throw new ApiException.BadRequest("MALFORMED_REQUEST",
                    "The request body does not match " + h.type().aggregate() + " (a value has the wrong type or format)");
        }
        Set<ConstraintViolation<Object>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
        return request;
    }

    /** Redacted copy for history and events (personal data, secret references, payment tokens). */
    public static Map<String, Object> redact(TypeHandler<?, ?> h, Map<String, Object> values) {
        Set<String> hidden = h.redactedFields();
        if (hidden.isEmpty()) {
            return values;
        }
        Map<String, Object> copy = new LinkedHashMap<>(values);
        for (String f : hidden) {
            Object v = copy.get(f);
            if (v instanceof Map<?, ?> m) {
                Map<String, Object> change = new LinkedHashMap<>();
                m.forEach((k, x) -> change.put(String.valueOf(k), x == null ? null : REDACTED));
                copy.put(f, change);
            } else if (v != null) {
                copy.put(f, REDACTED);
            }
        }
        return copy;
    }

    public static final String REDACTED = "[redacted]";

    private void fourEyes(GovernedEntity e, MasterType type) {
        if (currentActor.get().wrote(e.getUpdatedBy())) {
            throw new ApiException.BusinessRule("SECOND_PERSON_REQUIRED",
                    "You made the last change to this " + type.aggregate() + "; a different approver must review it");
        }
    }

    private static void requireActiveParents(TypeHandler<GovernedEntity, Object> h, GovernedEntity e) {
        for (GovernedEntity parent : h.parents(e)) {
            if (!parent.isActive()) {
                throw new ApiException.BusinessRule("PARENT_NOT_ACTIVE", "It refers to a record that is "
                        + parent.getLifecycleStatus() + " (" + parent.getClass().getSimpleName() + " #" + parent.getId()
                        + "); that record must be ACTIVE first");
            }
        }
    }

    private static void expect(GovernedEntity e, MasterType type, Action action, Lifecycle required) {
        if (e.getLifecycleStatus() != required) {
            throw invalid(type, String.valueOf(e.getId()), action, e.getLifecycleStatus(), required.name());
        }
    }

    private static ApiException invalid(MasterType type, String key, Action action, Lifecycle from, String required) {
        return new ApiException.Conflict("INVALID_TRANSITION", "Cannot " + action.name().toLowerCase(Locale.ROOT) + " a " + from
                + " " + type.aggregate() + " (" + key + "); it must be " + required);
    }

    public static Lifecycle parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return Lifecycle.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ApiException.BadRequest("INVALID_STATUS", "status must be one of ACTIVE, INACTIVE, DRAFT, ARCHIVED");
        }
    }

    public static Action parseAction(String action) {
        try {
            return Action.valueOf(action.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ApiException.NotFound("Life-cycle action", action);
        }
    }

    static Map<String, Object> diff(Map<String, Object> before, Map<String, Object> after) {
        Map<String, Object> changes = new LinkedHashMap<>();
        Set<String> keys = new LinkedHashSet<>(before.keySet());
        keys.addAll(after.keySet());
        for (String k : keys) {
            if (TypeHandler.META.contains(k)) {
                continue;
            }
            Object a = before.get(k);
            Object b = after.get(k);
            if (a instanceof java.math.BigDecimal x && b instanceof java.math.BigDecimal y && x.compareTo(y) == 0) {
                continue;   // 12 and 12.000000 are the same quantity
            }
            if (!Objects.equals(a == null ? null : a.toString(), b == null ? null : b.toString())) {
                changes.put(k, change(a, b));
            }
        }
        return changes;
    }

    static Map<String, Object> change(Object from, Object to) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", from);
        m.put("to", to);
        return m;
    }

    private static Set<String> intersect(Set<String> a, Set<String> b) {
        Set<String> r = new LinkedHashSet<>(a);
        r.retainAll(b);
        return r;
    }

    /** Every DRAFT across all types: the approver's work list. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> pendingApprovals(String tenant) {
        TenantContext.Scope scope = tenants.read(tenant);
        List<Map<String, Object>> drafts = new ArrayList<>();
        for (MasterType t : MasterType.values()) {
            TypeHandler<GovernedEntity, Object> h = handlers.get(t);
            for (GovernedEntity e : h.repository().findByTenantIdAndLifecycleStatus(scope.tenantId(), Lifecycle.DRAFT)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("type", t.name());
                m.put("collection", t.path());
                m.put("label", t.label());
                m.put("key", h.key(e));
                m.put("summary", h.summary(e));
                m.put("version", e.version());
                m.put("updatedBy", e.getUpdatedBy());
                m.put("updatedAt", e.getUpdatedAt());
                m.put("mine", currentActor.get().wrote(e.getUpdatedBy()));
                drafts.add(m);
            }
        }
        drafts.sort((x, y) -> ((Instant) x.get("updatedAt")).compareTo((Instant) y.get("updatedAt")));
        return drafts;
    }
}
