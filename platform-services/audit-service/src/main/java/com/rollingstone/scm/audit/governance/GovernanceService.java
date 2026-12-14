package com.rollingstone.scm.audit.governance;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.audit.common.error.ApiException;
import com.rollingstone.scm.audit.common.security.Actor;
import com.rollingstone.scm.audit.common.security.AuditAccessPolicy;
import com.rollingstone.scm.audit.common.security.CurrentActor;
import com.rollingstone.scm.audit.common.security.Roles;
import com.rollingstone.scm.audit.governance.GovernanceDtos.CreateHold;
import com.rollingstone.scm.audit.governance.GovernanceDtos.CreatePolicy;
import com.rollingstone.scm.audit.governance.GovernanceDtos.HoldView;
import com.rollingstone.scm.audit.governance.GovernanceDtos.PolicyView;
import com.rollingstone.scm.audit.governance.GovernanceDtos.PreviewRow;
import com.rollingstone.scm.audit.query.SelfAudit;

/**
 * Retention policies and legal holds. Every change is itself an ADMINISTRATION audit event (SEC-016).
 *
 * <p>Rules:</p>
 * <ul>
 *   <li>At most one enabled policy per (tenant, category); a tenant policy overrides the platform default.</li>
 *   <li>Archive retention can never be shorter than online retention (also a CHECK constraint).</li>
 *   <li>A legal hold must be released by a different person than the one who placed it (segregation of duties,
 *       SEC-013): one compromised or careless account cannot both place and lift a hold.</li>
 * </ul>
 */
@Service
public class GovernanceService {

    private final RetentionPolicy.Repository policies;
    private final LegalHold.Repository holds;
    private final AuditAccessPolicy access;
    private final CurrentActor currentActor;
    private final SelfAudit selfAudit;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public GovernanceService(RetentionPolicy.Repository policies, LegalHold.Repository holds, AuditAccessPolicy access,
                             CurrentActor currentActor, SelfAudit selfAudit, NamedParameterJdbcTemplate jdbc, Clock clock) {
        this.policies = policies;
        this.holds = holds;
        this.access = access;
        this.currentActor = currentActor;
        this.selfAudit = selfAudit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ retention policies

    /** Platform defaults plus, for tenant-scoped callers, only their own tenant's policies. */
    @PreAuthorize(Roles.CAN_READ_AUDIT)
    @Transactional(readOnly = true)
    public List<PolicyView> listPolicies() {
        AuditAccessPolicy.Scope scope = access.readScope();
        return policies.findAllByOrderByTenantIdAscEventCategoryAscPolicyCodeAsc().stream()
                .filter(p -> scope.global() || p.getTenantId() == null || p.getTenantId().equals(scope.tenantId()))
                .map(PolicyView::of).toList();
    }

    @PreAuthorize(Roles.CAN_GOVERN)
    @Transactional
    public PolicyView createPolicy(CreatePolicy cmd) {
        access.assertGlobal();
        if (cmd.archiveRetentionDays() < cmd.onlineRetentionDays()) {
            throw new ApiException.BusinessRule("INVALID_RETENTION_PERIOD",
                    "archiveRetentionDays must be greater than or equal to onlineRetentionDays");
        }
        if (policies.existsByPolicyCode(cmd.policyCode())) {
            throw new ApiException.Conflict("POLICY_CODE_EXISTS", "A retention policy with code " + cmd.policyCode() + " already exists");
        }
        String category = cmd.eventCategory().name();
        boolean defined = cmd.tenantId() == null ? policies.existsByTenantIdIsNullAndEventCategoryAndEnabledTrue(category)
                : policies.existsByTenantIdAndEventCategoryAndEnabledTrue(cmd.tenantId(), category);
        if (defined) {
            throw new ApiException.Conflict("POLICY_ALREADY_DEFINED",
                    "An enabled policy already covers " + category + " for this scope; disable it first");
        }
        RetentionPolicy saved = policies.save(new RetentionPolicy(cmd.policyCode(), cmd.tenantId(), category,
                cmd.onlineRetentionDays(), cmd.archiveRetentionDays(), approver(), clock.instant()));
        selfAudit.administration("RetentionPolicyCreated", "retention.policy.create", saved.getTenantId(), "RetentionPolicy",
                saved.getPolicyCode(), Map.of("category", category, "onlineRetentionDays", cmd.onlineRetentionDays(),
                        "archiveRetentionDays", cmd.archiveRetentionDays()));
        return PolicyView.of(saved);
    }

    @PreAuthorize(Roles.CAN_GOVERN)
    @Transactional
    public PolicyView setPolicyEnabled(String policyCode, boolean enabled) {
        access.assertGlobal();
        RetentionPolicy p = policies.findByPolicyCode(policyCode)
                .orElseThrow(() -> new ApiException.NotFound("Retention policy", policyCode));
        if (enabled && !p.isEnabled()) {
            boolean defined = p.getTenantId() == null
                    ? policies.existsByTenantIdIsNullAndEventCategoryAndEnabledTrue(p.getEventCategory())
                    : policies.existsByTenantIdAndEventCategoryAndEnabledTrue(p.getTenantId(), p.getEventCategory());
            if (defined) {
                throw new ApiException.Conflict("POLICY_ALREADY_DEFINED",
                        "Another enabled policy already covers " + p.getEventCategory() + " for this scope");
            }
        }
        p.setEnabled(enabled, approver(), clock.instant());
        selfAudit.administration(enabled ? "RetentionPolicyEnabled" : "RetentionPolicyDisabled", "retention.policy.state",
                p.getTenantId(), "RetentionPolicy", p.getPolicyCode(), Map.of("enabled", enabled));
        return PolicyView.of(p);
    }

    /**
     * Dry run of retention: per effective policy, how many events are past their online period, how many of those
     * a legal hold protects, and how many an archive/purge run could therefore move out of MySQL today.
     */
    @PreAuthorize(Roles.CAN_GOVERN)
    @Transactional(readOnly = true)
    public List<PreviewRow> preview() {
        access.assertGlobal();
        Instant now = clock.instant();
        List<PreviewRow> rows = new ArrayList<>();
        for (RetentionPolicy p : policies.findAllByOrderByTenantIdAscEventCategoryAscPolicyCodeAsc()) {
            if (!p.isEnabled()) {
                continue;
            }
            Instant cutoff = now.minus(Duration.ofDays(p.getOnlineRetentionDays()));
            MapSqlParameterSource params = new MapSqlParameterSource()
                    .addValue("category", p.getEventCategory()).addValue("cutoff", Timestamp.from(cutoff));
            String scope;
            if (p.getTenantId() != null) {
                scope = " AND e.tenant_id = :tenant";
                params.addValue("tenant", p.getTenantId());
            } else {
                // Platform default: every event whose tenant has no own enabled policy for this category.
                scope = " AND NOT EXISTS (SELECT 1 FROM audit_retention_policy t WHERE t.enabled AND t.tenant_id = e.tenant_id"
                        + " AND t.event_category = e.event_category)";
            }
            String base = "FROM audit_event e WHERE e.event_category = :category AND e.occurred_at < :cutoff" + scope;
            long eligible = count("SELECT COUNT(*) " + base, params);
            long held = count("SELECT COUNT(*) " + base + " AND EXISTS (SELECT 1 FROM audit_legal_hold h WHERE h.released_at IS NULL"
                    + " AND (h.tenant_id IS NULL OR h.tenant_id = e.tenant_id) AND e.occurred_at >= h.from_time"
                    + " AND (h.to_time IS NULL OR e.occurred_at <= h.to_time))", params);
            rows.add(new PreviewRow(p.getPolicyCode(), p.getTenantId(), p.getEventCategory(), p.getOnlineRetentionDays(),
                    cutoff, eligible, held, eligible - held));
        }
        return rows;
    }

    private long count(String sql, MapSqlParameterSource params) {
        Long n = jdbc.queryForObject(sql, params, Long.class);
        return n == null ? 0 : n;
    }

    // ------------------------------------------------------------------ legal holds

    @PreAuthorize(Roles.CAN_READ_AUDIT)
    @Transactional(readOnly = true)
    public List<HoldView> listHolds() {
        AuditAccessPolicy.Scope scope = access.readScope();
        return holds.findAllByOrderByCreatedAtDesc().stream()
                .filter(h -> scope.global() || h.getTenantId() == null || h.getTenantId().equals(scope.tenantId()))
                .map(HoldView::of).toList();
    }

    @PreAuthorize(Roles.CAN_GOVERN)
    @Transactional
    public HoldView createHold(CreateHold cmd) {
        access.assertGlobal();
        if (cmd.toTime() != null && cmd.toTime().isBefore(cmd.fromTime())) {
            throw new ApiException.BusinessRule("INVALID_HOLD_PERIOD", "toTime must not be before fromTime");
        }
        if (holds.existsByHoldCode(cmd.holdCode())) {
            throw new ApiException.Conflict("HOLD_CODE_EXISTS", "A legal hold with code " + cmd.holdCode() + " already exists");
        }
        LegalHold saved = holds.save(new LegalHold(cmd.holdCode(), cmd.tenantId(), cmd.fromTime(), cmd.toTime(),
                cmd.reason().trim(), approver(), clock.instant()));
        selfAudit.administration("LegalHoldPlaced", "legal-hold.create", saved.getTenantId(), "LegalHold", saved.getHoldCode(),
                Map.of("fromTime", cmd.fromTime().toString(), "toTime", String.valueOf(cmd.toTime())));
        return HoldView.of(saved);
    }

    @PreAuthorize(Roles.CAN_GOVERN)
    @Transactional
    public HoldView releaseHold(String holdCode) {
        access.assertGlobal();
        LegalHold h = holds.findByHoldCode(holdCode).orElseThrow(() -> new ApiException.NotFound("Legal hold", holdCode));
        if (!h.isActive()) {
            throw new ApiException.Conflict("HOLD_ALREADY_RELEASED", "Legal hold " + holdCode + " was already released");
        }
        Actor me = currentActor.get();
        if (h.getCreatedBy().endsWith("(" + me.subject() + ")")) {
            throw new ApiException.BusinessRule("SECOND_PERSON_REQUIRED",
                    "A legal hold must be released by a different person than the one who placed it");
        }
        h.release(approver(), clock.instant());
        selfAudit.administration("LegalHoldReleased", "legal-hold.release", h.getTenantId(), "LegalHold", h.getHoldCode(), Map.of());
        return HoldView.of(h);
    }

    private String approver() {
        String name = currentActor.get().auditName();
        return name.length() > 255 ? name.substring(0, 255) : name;
    }
}
