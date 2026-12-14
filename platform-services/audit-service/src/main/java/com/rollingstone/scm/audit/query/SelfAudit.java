package com.rollingstone.scm.audit.query;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.audit.common.security.Actor;
import com.rollingstone.scm.audit.common.security.CurrentActor;
import com.rollingstone.scm.audit.common.web.CorrelationIdFilter;
import com.rollingstone.scm.audit.config.ScmAuditProperties;
import com.rollingstone.scm.audit.event.AuditRecord;
import com.rollingstone.scm.audit.event.AuditTypes;
import com.rollingstone.scm.audit.event.IpAddresses;
import com.rollingstone.scm.audit.ingestion.IngestionService;

import tools.jackson.databind.json.JsonMapper;

/**
 * The audit trail audits itself: every search, read, export and denial in this service becomes an audit event
 * (category DATA_ACCESS, or AUTHORIZATION for denials). "Who looked at the evidence?" is itself evidence.
 * Written in its own transaction so it is kept even when the caller's request fails afterwards.
 */
@Component
public class SelfAudit {

    private static final Logger log = LoggerFactory.getLogger(SelfAudit.class);

    private final IngestionService ingestion;
    private final CurrentActor currentActor;
    private final ScmAuditProperties properties;
    private final JsonMapper mapper;
    private final Clock clock;

    public SelfAudit(IngestionService ingestion, CurrentActor currentActor, ScmAuditProperties properties, JsonMapper mapper,
                     Clock clock) {
        this.ingestion = ingestion;
        this.currentActor = currentActor;
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void dataAccess(String action, String tenantId, String resourceType, String resourceId, Map<String, ?> details) {
        record(AuditTypes.Category.DATA_ACCESS, "AuditTrailAccessed", action, tenantId, resourceType, resourceId,
                AuditTypes.Outcome.SUCCESS, null, details, null, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void administration(String eventType, String action, String tenantId, String resourceType, String resourceId,
                               Map<String, ?> details) {
        record(AuditTypes.Category.ADMINISTRATION, eventType, action, tenantId, resourceType, resourceId,
                AuditTypes.Outcome.SUCCESS, null, details, null, null);
    }

    /** SEC-015 for this service: an authenticated caller was refused. Never throws (it runs inside error handling). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void accessDenied(HttpServletRequest request, String errorCode) {
        try {
            String ip = null;
            try {
                ip = IpAddresses.normalize(request.getRemoteAddr());
            } catch (IllegalArgumentException ignored) {
                // not a literal (unix socket, test harness)
            }
            String ua = request.getHeader("User-Agent");
            AuditRecord.HttpDetail http = new AuditRecord.HttpDetail(request.getMethod(), truncate(request.getRequestURI(), 512),
                    403, ip, ua == null ? null : truncate(ua, 512), null, CorrelationIdFilter.current());
            AuditRecord.SecurityDetail security = new AuditRecord.SecurityDetail("bearer-or-session", "audit-service",
                    AuditTypes.Decision.DENY, null, null, null, null, errorCode);
            record(AuditTypes.Category.AUTHORIZATION, "AccessDenied", request.getMethod() + " " + truncate(request.getRequestURI(), 100),
                    currentActor.get().tenantId(), "Endpoint", truncate(request.getRequestURI(), 255), AuditTypes.Outcome.DENIED,
                    errorCode, Map.of(), http, security);
        } catch (RuntimeException e) {
            log.warn("Could not self-audit an access denial: {}", e.toString());
        }
    }

    private void record(AuditTypes.Category category, String eventType, String action, String tenantId, String resourceType,
                        String resourceId, AuditTypes.Outcome outcome, String reasonCode, Map<String, ?> details,
                        AuditRecord.HttpDetail http, AuditRecord.SecurityDetail security) {
        Actor a = currentActor.get();
        AuditTypes.ActorType actorType = switch (a.actorType()) {
            case USER -> AuditTypes.ActorType.USER;
            case SERVICE -> AuditTypes.ActorType.SERVICE;
            case AI_AGENT -> AuditTypes.ActorType.AI_AGENT;
            case SYSTEM -> AuditTypes.ActorType.SYSTEM;
        };
        ingestion.ingestDirect(new AuditRecord(UUID.randomUUID().toString(), tenantId, category, eventType, 1,
                properties.serviceName(), null, properties.environment(), actorType, a.issuer(), a.subject(), a.clientId(),
                truncate(action, 128), resourceType, resourceId == null ? null : truncate(resourceId, 255), outcome,
                outcome == AuditTypes.Outcome.DENIED ? AuditTypes.Severity.WARNING : AuditTypes.Severity.INFO, reasonCode,
                CorrelationIdFilter.current(), null, null, clock.instant(), mapper.valueToTree(details),
                AuditTypes.Classification.INTERNAL, http, security, null, null));
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
