package com.rollingstone.scm.gateway.management;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.gateway.audit.AuditEvents;
import com.rollingstone.scm.gateway.common.error.ApiException;
import com.rollingstone.scm.gateway.common.json.JsonSupport;
import com.rollingstone.scm.gateway.common.security.Actor;
import com.rollingstone.scm.gateway.common.security.CurrentActor;
import com.rollingstone.scm.gateway.management.ManagementDtos.*;
import com.rollingstone.scm.gateway.model.ConfigRevision;
import com.rollingstone.scm.gateway.model.TenantGatewayConfig;
import com.rollingstone.scm.gateway.runtime.RuntimeRegistry;
import com.rollingstone.scm.gateway.runtime.Snapshot;

/**
 * Change management for gateway configuration (four-eyes principle):
 * <pre>
 *   working copy --propose--> DRAFT --approve (another person)--> APPROVED --publish--> PUBLISHED (live)
 *                               \--reject--> REJECTED
 *   rollback = publish an older PUBLISHED revision again
 * </pre>
 * The live revision number is the only thing the runtime follows (tenant_gateway_config.config_revision).
 */
@Service
public class RevisionService {

    private final TenantScope scope;
    private final TenantGatewayConfig.Repository tenants;
    private final ConfigRevision.Repository revisions;
    private final WorkingCopy workingCopy;
    private final RuntimeRegistry runtime;
    private final AuditEvents audit;
    private final CurrentActor currentActor;
    private final JsonSupport json;
    private final Clock clock;

    public RevisionService(TenantScope scope, TenantGatewayConfig.Repository tenants, ConfigRevision.Repository revisions,
                           WorkingCopy workingCopy, RuntimeRegistry runtime, AuditEvents audit, CurrentActor currentActor,
                           JsonSupport json, Clock clock) {
        this.scope = scope;
        this.tenants = tenants;
        this.revisions = revisions;
        this.workingCopy = workingCopy;
        this.runtime = runtime;
        this.audit = audit;
        this.currentActor = currentActor;
        this.json = json;
        this.clock = clock;
    }

    // ---------------- queries ----------------

    @Transactional(readOnly = true)
    public List<TenantSummary> tenants() {
        return tenants.findAllByOrderByTenantCodeAsc().stream().filter(t -> scope.canSee(t.getTenantId())).map(this::summary).toList();
    }

    @Transactional(readOnly = true)
    public TenantDetail detail(String tenantId) {
        TenantGatewayConfig t = scope.require(tenantId);
        Snapshot live = t.getConfigRevision() == 0 ? null : revisions.findByTenantIdAndRevisionNo(tenantId, t.getConfigRevision())
                .map(r -> json.mapper().readValue(r.getConfigSnapshot(), Snapshot.class)).orElse(null);
        return workingCopy.detail(summary(t), live);
    }

    @Transactional(readOnly = true)
    public List<RevisionView> revisions(String tenantId) {
        TenantGatewayConfig t = scope.require(tenantId);
        return revisions.findByTenantIdOrderByRevisionNoDesc(tenantId).stream().map(r -> view(t, r, false)).toList();
    }

    @Transactional(readOnly = true)
    public RevisionView revision(String tenantId, long revisionNo) {
        TenantGatewayConfig t = scope.require(tenantId);
        return view(t, find(tenantId, revisionNo), true);
    }

    // ---------------- commands ----------------

    /** Freezes the validated working copy as a new DRAFT revision. */
    @Transactional
    public long propose(String tenantId) {
        TenantGatewayConfig t = scope.requireForWrite(tenantId);
        Snapshot s = workingCopy.snapshot(t);
        List<ConfigRevision> existing = revisions.findByTenantIdOrderByRevisionNoDesc(tenantId);
        if (existing.stream().anyMatch(r -> r.getStatus() == ConfigRevision.Status.DRAFT || r.getStatus() == ConfigRevision.Status.APPROVED)) {
            throw new ApiException.Conflict("REVISION_PENDING",
                    "Another revision is waiting for approval or publication; publish or reject it first");
        }
        long no = revisions.maxRevisionNo(tenantId) + 1;
        Actor a = currentActor.get();
        revisions.save(new ConfigRevision(tenantId, no, json.write(s), a.auditName(), clock.instant()));
        audit.configuration(tenantId, "GatewayRevisionProposed", "gateway.revision.propose", "GatewayConfigRevision",
                t.getTenantCode() + "#" + no, Map.of("revisionNo", no, "routes", s.routes().size(), "consumers", s.consumers().size()));
        return no;
    }

    @Transactional
    public void approve(String tenantId, long revisionNo, String comment) {
        decide(tenantId, revisionNo, comment, true);
    }

    @Transactional
    public void reject(String tenantId, long revisionNo, String comment) {
        decide(tenantId, revisionNo, comment, false);
    }

    private void decide(String tenantId, long revisionNo, String comment, boolean approve) {
        TenantGatewayConfig t = scope.requireForWrite(tenantId);
        ConfigRevision r = find(tenantId, revisionNo);
        if (r.getStatus() != ConfigRevision.Status.DRAFT) {
            throw new ApiException.Conflict("REVISION_NOT_DRAFT", "Revision " + revisionNo + " is " + r.getStatus() + ", not DRAFT");
        }
        Actor a = currentActor.get();
        if (r.getCreatedBy().endsWith("(" + a.subject() + ")")) {
            throw new ApiException.BusinessRule("SECOND_PERSON_REQUIRED",
                    "The person who proposed a revision cannot approve or reject it");
        }
        if (approve) {
            r.approve(a.auditName());
        } else {
            r.reject(a.auditName());
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("revisionNo", revisionNo);
        d.put("proposedBy", r.getCreatedBy());
        d.put("comment", comment);
        audit.configuration(tenantId, approve ? "GatewayRevisionApproved" : "GatewayRevisionRejected",
                approve ? "gateway.revision.approve" : "gateway.revision.reject", "GatewayConfigRevision",
                t.getTenantCode() + "#" + revisionNo, d);
    }

    /** Makes an APPROVED revision live, or re-publishes an earlier PUBLISHED one (rollback). */
    @Transactional
    public void publish(String tenantId, long revisionNo) {
        TenantGatewayConfig t = scope.requireForWrite(tenantId);
        ConfigRevision r = find(tenantId, revisionNo);
        if (r.getStatus() != ConfigRevision.Status.APPROVED && r.getStatus() != ConfigRevision.Status.PUBLISHED) {
            throw new ApiException.Conflict("REVISION_NOT_APPROVED", "Revision " + revisionNo + " is " + r.getStatus()
                    + "; only APPROVED (or previously PUBLISHED, to roll back) revisions can be published");
        }
        if (t.getConfigRevision() == revisionNo) {
            throw new ApiException.Conflict("REVISION_ALREADY_LIVE", "Revision " + revisionNo + " is already live");
        }
        long previous = t.getConfigRevision();
        boolean rollback = r.getStatus() == ConfigRevision.Status.PUBLISHED;
        r.published(clock.instant());
        t.publish(revisionNo);
        tenants.save(t);
        audit.configuration(tenantId, rollback ? "GatewayRevisionRolledBack" : "GatewayRevisionPublished",
                "gateway.revision.publish", "GatewayConfigRevision", t.getTenantCode() + "#" + revisionNo,
                Map.of("revisionNo", revisionNo, "previousRevisionNo", previous, "approvedBy",
                        r.getApprovedBy() == null ? "" : r.getApprovedBy()));
    }

    /** Applies newly published revisions on this instance right away (others follow within the refresh interval). */
    public void refreshRuntime() {
        runtime.refresh();
    }

    // ---------------- helpers ----------------

    private ConfigRevision find(String tenantId, long revisionNo) {
        return revisions.findByTenantIdAndRevisionNo(tenantId, revisionNo)
                .orElseThrow(() -> new ApiException.NotFound("Revision", revisionNo));
    }

    TenantSummary summary(TenantGatewayConfig t) {
        var latest = revisions.findByTenantIdOrderByRevisionNoDesc(t.getTenantId()).stream().findFirst();
        return new TenantSummary(t.getTenantId(), t.getTenantCode(), t.getStatus(), t.getConfigRevision(),
                latest.map(ConfigRevision::getRevisionNo).orElse(0L), latest.map(r -> r.getStatus().name()).orElse(null),
                t.isPlatform(), t.getUpdatedAt());
    }

    private RevisionView view(TenantGatewayConfig t, ConfigRevision r, boolean withSnapshot) {
        return new RevisionView(r.getRevisionNo(), r.getStatus().name(), r.getCreatedBy(), r.getCreatedAt(), r.getApprovedBy(),
                r.getPublishedAt(), t.getConfigRevision() == r.getRevisionNo(),
                withSnapshot ? json.mapper().readValue(r.getConfigSnapshot(), Object.class) : null);
    }
}
