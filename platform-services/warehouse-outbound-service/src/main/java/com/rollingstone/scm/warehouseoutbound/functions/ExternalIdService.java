package com.rollingstone.scm.warehouseoutbound.functions;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.warehouseoutbound.catalog.HandlerRegistry;
import com.rollingstone.scm.warehouseoutbound.catalog.MasterType;
import com.rollingstone.scm.warehouseoutbound.catalog.TypeHandler;
import com.rollingstone.scm.warehouseoutbound.change.BusinessAudit;
import com.rollingstone.scm.warehouseoutbound.change.ChangeRecorder;
import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.model.ExternalIdentifier;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantContext;

/** Links master data records to their ids in external systems (ERP, POS, e-commerce) and resolves incoming ids. */
@Service
public class ExternalIdService {

    public record LinkRequest(
            @NotBlank @Size(max = 64) String entityType,
            @NotBlank @Size(max = 64) String entityKey,
            @NotBlank @Pattern(regexp = "^[A-Z0-9][A-Z0-9._-]{0,63}$", message = "must be upper-case, e.g. SAP_S4") String sourceSystem,
            @NotBlank @Size(max = 191) String externalId) {
    }

    public record Link(String entityType, String entityKey, Long entityId, String sourceSystem, String externalId, java.time.Instant createdAt) {
    }

    private final TenantContext tenants;
    private final HandlerRegistry handlers;
    private final ExternalIdentifier.Repository links;
    private final ChangeRecorder recorder;
    private final EntityManager entityManager;
    private final Clock clock;

    public ExternalIdService(TenantContext tenants, HandlerRegistry handlers, ExternalIdentifier.Repository links,
                             ChangeRecorder recorder, EntityManager entityManager, Clock clock) {
        this.tenants = tenants;
        this.handlers = handlers;
        this.links = links;
        this.recorder = recorder;
        this.entityManager = entityManager;
        this.clock = clock;
    }

    @Transactional
    public Link link(String tenant, LinkRequest r) {
        TenantContext.Scope scope = tenants.write(tenant);
        MasterType type = type(r.entityType());
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        GovernedEntity e = h.find(scope.tenantId(), r.entityKey()).orElseThrow(() -> new ApiException.NotFound(type.aggregate(), r.entityKey()));
        ExternalIdentifier.Key key = new ExternalIdentifier.Key(scope.tenantId(), type.name(), r.sourceSystem(), r.externalId());
        ExternalIdentifier existing = links.findById(key).orElse(null);
        if (existing != null) {
            if (existing.getEntityId().equals(e.getId())) {
                return view(type, h.key(e), existing);
            }
            throw new ApiException.Conflict("EXTERNAL_ID_TAKEN", r.sourceSystem() + " id '" + r.externalId() + "' is already linked to another "
                    + type.aggregate());
        }
        ExternalIdentifier link = links.save(new ExternalIdentifier(scope.tenantId(), type.name(), e.getId(), r.sourceSystem(),
                r.externalId(), clock.instant()));
        changed(type, h, e, "ExternalIdLinked", Map.of("externalId." + r.sourceSystem(), change(null, r.externalId())));
        return view(type, h.key(e), link);
    }

    @Transactional
    public void unlink(String tenant, String entityType, String sourceSystem, String externalId) {
        TenantContext.Scope scope = tenants.write(tenant);
        MasterType type = type(entityType);
        ExternalIdentifier link = links.findById(new ExternalIdentifier.Key(scope.tenantId(), type.name(), sourceSystem, externalId))
                .orElseThrow(() -> new ApiException.NotFound("External identifier", sourceSystem + "/" + externalId));
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        GovernedEntity e = h.repository().findByTenantIdAndId(scope.tenantId(), link.getEntityId()).orElseThrow();
        links.delete(link);
        changed(type, h, e, "ExternalIdUnlinked", Map.of("externalId." + sourceSystem, change(externalId, null)));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> resolve(String tenant, String entityType, String sourceSystem, String externalId) {
        TenantContext.Scope scope = tenants.read(tenant);
        MasterType type = type(entityType);
        ExternalIdentifier link = links.findById(new ExternalIdentifier.Key(scope.tenantId(), type.name(), sourceSystem, externalId))
                .orElseThrow(() -> new ApiException.NotFound("External identifier", sourceSystem + "/" + externalId));
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        return h.view(h.repository().findByTenantIdAndId(scope.tenantId(), link.getEntityId()).orElseThrow());
    }

    @Transactional(readOnly = true)
    public List<Link> list(String tenant, MasterType type, String entityKey) {
        TenantContext.Scope scope = tenants.read(tenant);
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        GovernedEntity e = h.find(scope.tenantId(), entityKey).orElseThrow(() -> new ApiException.NotFound(type.aggregate(), entityKey));
        return links.findByTenantIdAndEntityTypeAndEntityIdOrderBySourceSystem(scope.tenantId(), type.name(), e.getId()).stream()
                .map(l -> view(type, h.key(e), l)).toList();
    }

    /** The link is part of the record's content: its version moves and the change is recorded. */
    private void changed(MasterType type, TypeHandler<GovernedEntity, Object> h, GovernedEntity e, String event, Map<String, Object> changes) {
        entityManager.lock(e, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
        entityManager.flush();
        recorder.record(type, e, h.key(e), BusinessAudit.Operation.UPDATE, event, changes, null, h.view(e));
    }

    private MasterType type(String name) {
        MasterType t = handlers.byName(name);
        if (t == null) {
            throw new ApiException.BadRequest("UNKNOWN_TYPE", "Unknown master data type '" + name + "'");
        }
        return t;
    }

    private static Link view(MasterType type, String key, ExternalIdentifier l) {
        return new Link(type.name(), key, l.getEntityId(), l.getSourceSystem(), l.getExternalId(), l.getCreatedAt());
    }

    private static Map<String, Object> change(Object from, Object to) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", from);
        m.put("to", to);
        return m;
    }
}
