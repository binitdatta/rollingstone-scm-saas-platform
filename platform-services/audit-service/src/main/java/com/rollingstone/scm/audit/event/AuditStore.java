package com.rollingstone.scm.audit.event;

import java.time.Clock;
import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.function.Function;
import java.util.Optional;
import java.util.Map;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.audit.common.json.JsonSupport;

/**
 * The only writer of evidence rows. Persists an {@link AuditRecord} as one {@code audit_event} row plus its detail
 * rows, stamped with the integrity hash; and rebuilds the record from those rows to verify the hash later.
 *
 * <p>JSON values are stored in canonical form (sorted keys) - exactly the text that was hashed.</p>
 */
@Component
public class AuditStore {

    /** Result of an integrity check: stored hash vs. hash recomputed from the rows as they are now. */
    public record Integrity(String algorithm, String storedSha256, String computedSha256, boolean valid) {
    }

    private final AuditEvent.Repository events;
    private final AuditHttpDetail.Repository httpDetails;
    private final AuditSecurityDetail.Repository securityDetails;
    private final AuditDataChange.Repository dataChanges;
    private final AuditAiDetail.Repository aiDetails;
    private final AuditRecordHasher hasher;
    private final JsonSupport json;
    private final Clock clock;

    public AuditStore(AuditEvent.Repository events, AuditHttpDetail.Repository httpDetails,
                      AuditSecurityDetail.Repository securityDetails, AuditDataChange.Repository dataChanges,
                      AuditAiDetail.Repository aiDetails, AuditRecordHasher hasher, JsonSupport json, Clock clock) {
        this.events = events;
        this.httpDetails = httpDetails;
        this.securityDetails = securityDetails;
        this.dataChanges = dataChanges;
        this.aiDetails = aiDetails;
        this.hasher = hasher;
        this.json = json;
        this.clock = clock;
    }

    /** Stores the record; must run inside the caller's transaction (ingestion receipt commits with it). */
    @Transactional(propagation = Propagation.MANDATORY)
    public AuditEvent store(AuditRecord record) {
        AuditEvent event = events.saveAndFlush(new AuditEvent(record, hasher.canonicalText(record.metadata()),
                hasher.hash(record), clock.instant()));
        Long id = event.getAuditId();
        if (record.http() != null) {
            httpDetails.save(new AuditHttpDetail(id, record.http()));
        }
        if (record.security() != null) {
            AuditRecord.SecurityDetail s = record.security();
            securityDetails.save(new AuditSecurityDetail(id, s, hasher.canonicalText(s.requestedScopes()),
                    hasher.canonicalText(s.grantedScopes())));
        }
        for (AuditRecord.DataChange c : record.dataChanges()) {
            dataChanges.save(new AuditDataChange(id, c, hasher.canonicalText(c.changedFields()),
                    hasher.canonicalText(c.beforeRedacted()), hasher.canonicalText(c.afterRedacted())));
        }
        if (record.ai() != null) {
            aiDetails.save(new AuditAiDetail(id, record.ai()));
        }
        return event;
    }

    /** Rebuilds the normalized record from the stored rows. */
    @Transactional(readOnly = true)
    public AuditRecord load(AuditEvent e) {
        return loadAll(List.of(e)).getFirst();
    }

    /** The same for many events, in their order: one query per detail table instead of four per event (exports). */
    @Transactional(readOnly = true)
    public List<AuditRecord> loadAll(List<AuditEvent> events) {
        List<Long> ids = events.stream().map(AuditEvent::getAuditId).toList();
        Map<Long, AuditHttpDetail> http = byId(httpDetails.findAllById(ids), AuditHttpDetail::getAuditId);
        Map<Long, AuditSecurityDetail> security = byId(securityDetails.findAllById(ids), AuditSecurityDetail::getAuditId);
        Map<Long, AuditAiDetail> ai = byId(aiDetails.findAllById(ids), AuditAiDetail::getAuditId);
        Map<Long, List<AuditDataChange>> changes = dataChanges.findByAuditIdInOrderByChangeIdAsc(ids).stream()
                .collect(Collectors.groupingBy(AuditDataChange::getAuditId));
        return events.stream().map(e -> record(e, http.get(e.getAuditId()), security.get(e.getAuditId()),
                changes.getOrDefault(e.getAuditId(), List.of()), ai.get(e.getAuditId()))).toList();
    }

    private static <T> Map<Long, T> byId(List<T> rows, Function<T, Long> id) {
        return rows.stream().collect(Collectors.toMap(id, Function.identity()));
    }

    private AuditRecord record(AuditEvent e, AuditHttpDetail httpRow, AuditSecurityDetail securityRow,
                               List<AuditDataChange> changeRows, AuditAiDetail aiRow) {
        AuditRecord.HttpDetail http = Optional.ofNullable(httpRow).map(AuditHttpDetail::toRecord).orElse(null);
        AuditRecord.SecurityDetail security = Optional.ofNullable(securityRow)
                .map(s -> new AuditRecord.SecurityDetail(s.getAuthenticationMethod(), s.getAuthorizationPolicy(),
                        s.getDecision(), AuditRecordHasher.hex(s.getTokenIdHash()), AuditRecordHasher.hex(s.getSessionIdHash()),
                        json.read(s.getRequestedScopes()), json.read(s.getGrantedScopes()), s.getFailureCode()))
                .orElse(null);
        List<AuditRecord.DataChange> changes = changeRows.stream()
                .map(c -> new AuditRecord.DataChange(c.getEntityType(), c.getEntityId(), c.getOperation(),
                        json.read(c.getChangedFields()), json.read(c.getBeforeRedacted()), json.read(c.getAfterRedacted())))
                .toList();
        AuditRecord.AiDetail ai = Optional.ofNullable(aiRow).map(AuditAiDetail::toRecord).orElse(null);
        return new AuditRecord(e.getEventId(), e.getTenantId(), e.getCategory(), e.getEventType(), e.getSchemaVersion(),
                e.getSourceService(), e.getSourceInstance(), e.getEnvironment(), e.getActorType(), e.getActorIssuer(),
                e.getActorSubject(), e.getActorClientId(), e.getActionName(), e.getResourceType(), e.getResourceId(),
                e.getOutcome(), e.getSeverity(), e.getReasonCode(), e.getCorrelationId(), e.getTraceId(), e.getSpanId(),
                e.getOccurredAt(), json.read(e.getMetadata()), e.getDataClassification(), http, security, changes, ai);
    }

    @Transactional(readOnly = true)
    public Integrity verify(AuditEvent e) {
        byte[] computed = hasher.hash(load(e));
        return new Integrity(AuditRecordHasher.ALGORITHM, AuditRecordHasher.hex(e.getPayloadSha256()),
                AuditRecordHasher.hex(computed), Arrays.equals(computed, e.getPayloadSha256()));
    }
}
